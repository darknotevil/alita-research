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

/** A non-interactive HUD. One read-only root collector is active only with screen on. */
public class OverlayService extends Service {
    static final String TAG="TvDiagnostics";
    static final String PREFS="hud";
    private static final long STALE_MS=6500;
    private final Handler main=new Handler();
    private WindowManager wm;
    private TextView view;
    private WindowManager.LayoutParams layout;
    private SharedPreferences prefs;
    private volatile Telemetry latest;
    private volatile String collectorStatus="Ожидание root-сборщика…";
    private volatile boolean destroyed=false;
    private volatile boolean screenOn;
    private volatile Thread worker;
    private volatile LoopbackAdb connection;

    private volatile long workerId=0;
    private String lastText="";
    private float apiHz;
    private final Object processLock=new Object();
    private final BroadcastReceiver screenReceiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){
            String action=intent.getAction();
            if(Intent.ACTION_SCREEN_OFF.equals(action)){
                screenOn=false;latest=null;updateVisibility();stopCollector();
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
                String text=s==null ? "TV DIAGNOSTICS\n"+collectorStatus+"\nДанные: N/A" : s.render(prefs.getBoolean("compact",false),apiHz,SystemClock.elapsedRealtime());
                if(!text.equals(lastText)){view.setText(text);lastText=text;}
            }
        }catch(Throwable e){Log.w(TAG,"render",e);}
        main.postDelayed(this,500);
    }};

    @Override public void onCreate(){
        super.onCreate();
        prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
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
        screenOn=((PowerManager)getSystemService(POWER_SERVICE)).isInteractive();
        main.post(renderTick);
    }

    private void createOverlay(){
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

    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(!Settings.canDrawOverlays(this)){stopSelf();return START_NOT_STICKY;}
        if(intent!=null && "stop".equals(intent.getStringExtra("command"))){
            prefs.edit().putBoolean("enabled",false).apply();stopSelf();return START_NOT_STICKY;
        }
        prefs.edit().putBoolean("enabled",true).apply();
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
        LoopbackAdb local=null;Thread ping=null;
        try{
            collectorStatus="Подключение к локальному ADB…";
            File script=extract("collector.sh"),dex=extract("collector.dex");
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
                        saveSample(json.toString());
                    }else if("status".equals(json.optString("type"))){collectorStatus=json.optBoolean("ready",false)?"Сборщик готов":"Сборщик: "+json.optString("error","ожидание");}
                }catch(Exception e){Log.w(TAG,"Invalid telemetry line",e);}
            }
        }catch(Throwable e){collectorStatus="Сборщик недоступен: "+e.getMessage();Log.e(TAG,"collector",e);}
        finally{
            if(ping!=null)ping.interrupt();
            if(local!=null)try{local.close();}catch(IOException ignored){}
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
    private void saveSample(String line){
        try{
            File tmp=new File(getFilesDir(),"latest.json.tmp"),dst=new File(getFilesDir(),"latest.json");
            try(FileOutputStream o=new FileOutputStream(tmp)){o.write((line+"\n").getBytes("UTF-8"));}
            if(!tmp.renameTo(dst))Log.w(TAG,"latest.json atomic rename failed");
            if(prefs.getBoolean("record",false)){
                File log=new File(getFilesDir(),"telemetry.ndjson");
                if(log.length()>4*1024*1024){File old=new File(getFilesDir(),"telemetry.previous.ndjson");old.delete();log.renameTo(old);}
                try(FileOutputStream o=new FileOutputStream(log,true)){o.write((line+"\n").getBytes("UTF-8"));}
                saveCsv(line);
            }
        }catch(IOException e){Log.w(TAG,"sample persistence",e);}
    }
    private void saveCsv(String line)throws IOException{
        try{
            JSONObject j=new JSONObject(line);File csv=new File(getFilesDir(),"telemetry.csv");
            if(csv.length()>2*1024*1024)csv.delete();
            // Rotate on format change: an old header without the trailing columns would
            // misalign every appended row. A fresh file re-writes the current header.
            if(csv.exists()&&csv.length()>0){
                try(java.io.RandomAccessFile rf=new java.io.RandomAccessFile(csv,"r")){
                    byte[] head=new byte[64];int got=rf.read(head);String first=got>0?new String(head,0,got,"UTF-8"):"";
                    if(first.contains("\n")&&!first.substring(0,first.indexOf('\n')).contains("cpu_volt_mv"))csv.delete();
                }
            }
            boolean header=!csv.exists();
            try(FileOutputStream o=new FileOutputStream(csv,true)){
                if(header)o.write("elapsed_ms,ui_vsync_hz,dms_input_millihz,dms_output_millihz,xc_ip_period_ms,xc_op_period_ms,memc_switch,memc_effect,cpu_load_pct,ram_total_kb,ram_available_kb,cpu_temp_c,cpu_volt_mv\n".getBytes("UTF-8"));
                StringBuilder b=new StringBuilder();b.append(j.optLong("sampled_elapsed_ms",j.optLong("timestamp_elapsed_ms",j.optLong("t_ms",-1))));
                for(String key:new String[]{"ui_vsync_hz","dms_input_millihz","dms_output_millihz","xc_ip_period_ms","xc_op_period_ms","memc_switch","memc_effect","cpu_load_pct","ram_total_kb","ram_available_kb","cpu_temp_c","cpu_volt_mv"}){
                    JSONObject f=j.optJSONObject(key);b.append(',');if(f!=null&&f.optBoolean("valid",false)&&!f.isNull("value"))b.append(f.opt("value"));
                }
                b.append('\n');o.write(b.toString().getBytes("UTF-8"));
            }
        }catch(org.json.JSONException e){throw new IOException(e);}
    }
    @Override public void onDestroy(){
        destroyed=true;main.removeCallbacksAndMessages(null);stopCollector();
        try{unregisterReceiver(screenReceiver);}catch(Exception ignored){}
        if(wm!=null&&view!=null)try{wm.removeView(view);}catch(Exception ignored){}
        stopForeground(true);super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent){return null;}
}
