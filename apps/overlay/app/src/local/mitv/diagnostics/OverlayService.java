/* Derived from libai4hao/android-fps-overlay, MIT. Alita telemetry adaptation. */
package local.mitv.diagnostics;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import org.json.JSONObject;
import java.io.*;
import java.util.Locale;

/** A non-interactive HUD. One read-only root collector is active only with screen on.
 *  Samples leave the device only through logcat (tag TvDiag); no file is written.
 *  In hidden mode there is no window at all: the collector runs for the log alone. */
public class OverlayService extends Service {
    static final String TAG=LogLine.TAG;
    static final String PREFS="hud";
    private static final long STALE_MS=6500;
    private final Handler main=new Handler();
    private WindowManager wm;
    private TextView view;
    private WindowManager.LayoutParams layout;
    private SharedPreferences prefs;
    private volatile Telemetry latest;
    /** Last accepted Moonlight latency broadcast; expires on its own TTL when the
     *  sender goes quiet (input on HDMI). Untrusted: display and log only. */
    private volatile MoonLatency moon;
    private volatile String collectorStatus="Ожидание root-сборщика…";
    private volatile boolean destroyed=false;
    private volatile boolean screenOn;
    private volatile Thread worker;
    private volatile LoopbackAdb connection;

    private volatile long workerId=0;
    private String lastText="";
    private String appVersion="unknown";
    /** Log state of one collector run. The meta line is repeated only when the vocabulary
     *  changes, and the sequence of the last published sample belongs to this run only. */
    private static final class Run { String metaKey; long sequence=-1; }
    private float apiHz;
    private final Object processLock=new Object();
    private final BroadcastReceiver screenReceiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){
            String action=intent.getAction();
            if(Intent.ACTION_SCREEN_OFF.equals(action)){
                screenOn=false;latest=null;moon=null;updateVisibility();stopCollector();
            }else if(Intent.ACTION_SCREEN_ON.equals(action)){
                screenOn=true;latest=null;updateVisibility();startCollector();
            }
        }
    };
    private final Runnable renderTick=new Runnable(){@Override public void run(){
        if(destroyed)return;
        try{
            updateVisibility();
            if(screenOn && view!=null){
                Telemetry s=latest;
                String text=s==null ? "TV DIAGNOSTICS\n"+collectorStatus+"\nДанные: N/A" : s.render(prefs.getBoolean("compact",false),apiHz,SystemClock.elapsedRealtime(),moon);
                if(!text.equals(lastText)){view.setText(text);lastText=text;}
            }
        }catch(Throwable e){Log.w(TAG,"render",e);}
        main.postDelayed(this,500);
    }};

    @Override public void onCreate(){
        super.onCreate();
        prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
        removeLegacyTelemetry();
        try{appVersion=String.valueOf(getPackageManager().getPackageInfo(getPackageName(),0).versionName);}catch(Exception ignored){}
        NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel channel=new NotificationChannel("diagnostics","TV Diagnostics",NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null,null);nm.createNotificationChannel(channel);
        Intent open=new Intent(this,MainActivity.class);
        PendingIntent pi=PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n=new Notification.Builder(this,"diagnostics")
            .setSmallIcon(android.R.drawable.ic_menu_info_details).setContentTitle("TV Diagnostics")
            .setContentText("Диагностика экрана и системы").setContentIntent(pi).setOngoing(true).build();
        startForeground(1,n);
        if(!Settings.canDrawOverlays(this)){
            Log.e(TAG,"Overlay permission missing");stopSelf();return;
        }
        wm=(WindowManager)getSystemService(WINDOW_SERVICE);
        apiHz=wm.getDefaultDisplay().getRefreshRate();
        createOverlay();
        IntentFilter filter=new IntentFilter();filter.addAction(Intent.ACTION_SCREEN_OFF);filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenReceiver,filter);
        // Moonlight Debug targets this package once per second; the receiver exists
        // only while the service lives and is never in the manifest.
        registerReceiver(moonReceiver,new IntentFilter(MoonLatency.ACTION));
        screenOn=((PowerManager)getSystemService(POWER_SERVICE)).isInteractive();
        main.post(renderTick);
    }

    /** Hidden mode keeps the collector and the logcat stream running with no window on screen. */
    private void createOverlay(){
        if(prefs.getBoolean("hidden",false)){view=null;layout=null;return;}
        view=new TextView(this);view.setTextColor(Color.WHITE);view.setTypeface(Typeface.MONOSPACE);
        view.setIncludeFontPadding(false);view.setPadding(dp(10),dp(7),dp(10),dp(7));
        GradientDrawable bg=new GradientDrawable();bg.setColor(0xE0101318);bg.setCornerRadius(dp(5));view.setBackground(bg);
        layout=new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE |
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT);
        applyAppearance();
        try{wm.addView(view,layout);}catch(Throwable e){Log.e(TAG,"addView",e);stopSelf();}
    }
    private void removeOverlay(){
        try{if(wm!=null&&view!=null)wm.removeView(view);}catch(Throwable ignored){}
        view=null;layout=null;lastText="";
    }
    private int dp(int n){return (int)TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,n,getResources().getDisplayMetrics());}
    private void applyAppearance(){
        if(view==null||layout==null)return;
        String corner=prefs.getString("corner","top_left");
        layout.gravity=corner.endsWith("right")?Gravity.RIGHT:Gravity.LEFT;
        layout.gravity|=corner.startsWith("bottom")?Gravity.BOTTOM:Gravity.TOP;
        layout.x=dp(18);layout.y=dp(18);
        layout.alpha=Math.max(.35f,Math.min(.85f,prefs.getFloat("opacity",.8f)));
        view.setTextSize(Math.max(11,Math.min(24,prefs.getInt("size",14))));
        view.setMaxWidth(dp(700));
    }
    private void updateVisibility(){if(view!=null)view.setVisibility(screenOn?View.VISIBLE:View.GONE);}

    /** Moonlight latency broadcasts: every extra must be a number, and MoonLatency
     *  rejects samples that are incomplete, out of range, stale or in the future.
     *  A rejected broadcast keeps the previous good sample, which expires by its
     *  own TTL; the data is never used for anything but display and the log. */
    private final BroadcastReceiver moonReceiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){
            if(intent==null||!MoonLatency.ACTION.equals(intent.getAction()))return;
            MoonLatency parsed=MoonLatency.parse(num(intent,"t"),num(intent,"n"),num(intent,"dec"),num(intent,"hand"),
                num(intent,"post"),num(intent,"ready"),num(intent,"total"),num(intent,"p95"),SystemClock.elapsedRealtime());
            if(parsed!=null)moon=parsed;
        }
        /** Any numeric extra type becomes its long value; a missing, null or
         *  non-numeric extra (malformed) is null and drops the sample. */
        private Long num(Intent i,String key){
            Object o=i.getExtras()==null?null:i.getExtras().get(key);
            return o instanceof Number?Long.valueOf(((Number)o).longValue()):null;
        }
    };

    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(!Settings.canDrawOverlays(this)){stopSelf();return START_NOT_STICKY;}
        if(intent!=null && "stop".equals(intent.getStringExtra("command"))){
            prefs.edit().putBoolean("enabled",false).apply();stopSelf();return START_NOT_STICKY;
        }
        prefs.edit().putBoolean("enabled",true).apply();
        // The window follows the current preference, so a "config --ez hidden" broadcast
        // reaches a service that is already running.
        boolean hide=prefs.getBoolean("hidden",false);
        if(hide&&view!=null)removeOverlay();else if(!hide&&view==null)createOverlay();
        if(view!=null){applyAppearance();try{wm.updateViewLayout(view,layout);}catch(Throwable ignored){}}
        if(screenOn)startCollector();
        return START_NOT_STICKY;
    }
    /** Unloading the app from Recents is the off switch: persist the off state so
     * autostart and WakeReceiver "config" do not resurrect the HUD, then stop
     * cleanly; onDestroy removes the window and lets the collector restore
     * diagnostics state. */
    @Override public void onTaskRemoved(Intent rootIntent){
        prefs.edit().putBoolean("enabled",false).apply();
        stopSelf();
    }

    private void startCollector(){
        synchronized(processLock){
            if(destroyed || !screenOn || worker!=null)return;
            final long id=++workerId;
            worker=new Thread(new Runnable(){@Override public void run(){runCollector(id);}},"tv-collector");
            worker.start();
        }
    }
    private File extract(String name)throws IOException{
        File dir=new File(getFilesDir(),"collector");if(!dir.exists()&&!dir.mkdirs())throw new IOException("Cannot create collector directory");
        File target=new File(dir,name),tmp=new File(dir,name+".tmp");
        try(InputStream in=getAssets().open(name);FileOutputStream out=new FileOutputStream(tmp)){
            byte[] b=new byte[16384];int n;while((n=in.read(b))>=0)out.write(b,0,n);out.getFD().sync();
        }
        if(!tmp.renameTo(target)){tmp.delete();throw new IOException("Cannot install collector asset: "+name);}
        target.setReadable(true,true);target.setWritable(true,true);
        return target;
    }
    private boolean wanted(long id){return !destroyed&&screenOn&&id==workerId;}
    private static String quote(String value){return "'"+value.replace("'","'\"'\"'")+"'";}
    private void runCollector(final long id){
        LoopbackAdb local=null;Thread ping=null;String runError=null;
        final Run run=new Run();
        try{
            collectorStatus="Подключение к локальному ADB…";
            File script=extract("collector.sh"),dex=extract("collector.dex");
            try {
                if(!extract("game_mode_probe").setExecutable(true,true)) Log.w(TAG,"GM probe unavailable");
            } catch(IOException e) { Log.w(TAG,"GM probe extraction failed",e); }
            File gpuProbe=extract("gpu_counters_probe");
            if(!gpuProbe.setExecutable(true,true))throw new IOException("Cannot mark GPU probe executable");
            if(!wanted(id))return;
            local=new LoopbackAdb("su 0 sh "+quote(script.getAbsolutePath())+" "+quote(dex.getAbsolutePath()));
            final LoopbackAdb launched=local;
            synchronized(processLock){connection=local;}
            ping=new Thread(new Runnable(){@Override public void run(){
                while(wanted(id)){
                    try{launched.command("PING");Thread.sleep(2000);}
                    catch(Exception e){break;}
                }
                try{launched.command("STOP");}catch(IOException ignored){}
            }},"tv-collector-heartbeat");ping.setDaemon(true);ping.start();
            String line;while((line=local.readLine())!=null){
                // Continue draining after STOP until remote CLSE, so the root helper
                // can restore diagnostic state before its transport is closed.
                if(!wanted(id))continue;
                if(!line.startsWith("{"))continue; // Legacy PTY echoes PING, plus vendor logs.
                try{
                    JSONObject json=new JSONObject(line);
                    if("sample".equals(json.optString("type"))){
                        latest=new Telemetry(json,SystemClock.elapsedRealtime());collectorStatus="Данные получены";
                        publishSample(json,run);
                    }else if("status".equals(json.optString("type"))){Log.w(TAG,LogLine.status(json));collectorStatus=json.optBoolean("ready",false)?"Сборщик готов":"Сборщик: "+json.optString("error","ожидание");}
                }catch(Exception e){Log.w(TAG,"Invalid telemetry line",e);}
            }
        }catch(Throwable e){runError=String.valueOf(e.getMessage());collectorStatus="Сборщик недоступен: "+e.getMessage();Log.e(TAG,"collector",e);}
        finally{
            if(ping!=null)ping.interrupt();
            if(local!=null)try{local.close();}catch(IOException ignored){}
            // Before the run slot is released: no younger run can start first, and
            // last_sequence always belongs to the run that is ending.
            Log.i(TAG,LogLine.stopped(run.sequence,SystemClock.elapsedRealtime(),runError));
            synchronized(processLock){if(connection==local)connection=null;worker=null;}
            main.post(new Runnable(){@Override public void run(){
                if(!destroyed&&screenOn){collectorStatus="Сборщик завершился; повторите запуск";}
            }});
        }
    }
    private void stopCollector(){
        final LoopbackAdb current;
        synchronized(processLock){workerId++;current=connection;}
        if(current!=null){Thread close=new Thread(new Runnable(){@Override public void run(){
            try{current.command("STOP");}catch(Exception ignored){}
            // No aggressive process kill: the collector has a15s heartbeat watchdog.
            // Keep the stream reader alive for orderly cleanup, then bound transport lifetime.
            try{Thread.sleep(18000);}catch(InterruptedException ignored){}
            try{current.close();}catch(IOException ignored){}
        }},"tv-collector-stop");close.setDaemon(true);close.start();}
        Thread finish=new Thread(new Runnable(){@Override public void run(){
            Thread old=worker;
            if(old!=null)try{old.join(19000);}catch(InterruptedException ignored){}
            main.post(new Runnable(){@Override public void run(){if(!destroyed&&screenOn)startCollector();}});
        }},"tv-collector-stop-wait");finish.setDaemon(true);finish.start();
    }
    /** One bounded JSON line per sample, preceded by a meta line whenever the field
     *  sources of this run differ from the last ones sent. */
    private void publishSample(JSONObject json,Run run){
        try{
            boolean hidden=prefs.getBoolean("hidden",false);
            String key=appVersion+"/"+hidden+"/"+LogLine.sources(json);
            if(!key.equals(run.metaKey)){Log.i(TAG,LogLine.meta(json,appVersion,hidden));run.metaKey=key;}
            // Moonlight fields are app-side measurements with units in the key, not
            // collector fields: the projection passes them through and meta is unchanged.
            MoonLatency m=moon;
            if(m!=null&&m.fresh(SystemClock.elapsedRealtime())){
                json=new JSONObject(json.toString()); // never mutate the stored sample
                json.put(MoonLatency.KEY_T,m.t).put(MoonLatency.KEY_N,m.n)
                    .put(MoonLatency.KEY_DEC,m.dec).put(MoonLatency.KEY_HAND,m.hand).put(MoonLatency.KEY_POST,m.post)
                    .put(MoonLatency.KEY_READY,m.ready).put(MoonLatency.KEY_TOTAL,m.total).put(MoonLatency.KEY_P95,m.p95);
            }
            Log.i(TAG,LogLine.render(json));
            run.sequence=json.optLong("sequence",run.sequence);
        }catch(org.json.JSONException e){Log.w(TAG,"sample projection",e);}
    }
    /** Versions up to 0.1.5 kept latest.json and, when recording, telemetry.* files
     *  here. They outlived the collector and were read as current measurements after a
     *  stop or a reboot. Nothing is written now; stale copies go at every start. */
    private void removeLegacyTelemetry(){
        for(String name:new String[]{"latest.json","latest.json.tmp","telemetry.ndjson","telemetry.previous.ndjson","telemetry.csv"}){
            File file=new File(getFilesDir(),name);
            if(file.exists()&&!file.delete())Log.w(TAG,"cannot remove legacy "+name);
        }
    }
    @Override public void onDestroy(){
        destroyed=true;main.removeCallbacksAndMessages(null);stopCollector();
        try{unregisterReceiver(screenReceiver);}catch(Exception ignored){}
        try{unregisterReceiver(moonReceiver);}catch(Exception ignored){}
        if(wm!=null&&view!=null)try{wm.removeView(view);}catch(Exception ignored){}
        stopForeground(true);super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent){return null;}
}
