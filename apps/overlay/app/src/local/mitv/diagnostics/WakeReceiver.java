package local.mitv.diagnostics;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** ADB-only control. Manifest DUMP permission prevents ordinary apps from invoking it. */
public class WakeReceiver extends BroadcastReceiver {
    public static final String ACTION="local.mitv.diagnostics.CONTROL";
    @Override public void onReceive(Context context,Intent intent){
        if(intent==null || !ACTION.equals(intent.getAction()))return;
        String command=intent.getStringExtra("command");if(command==null)command="start";
        SharedPreferences prefs=context.getSharedPreferences(OverlayService.PREFS,Context.MODE_PRIVATE);
        if("stop".equals(command)){
            prefs.edit().putBoolean("enabled",false).apply();
            context.stopService(new Intent(context,OverlayService.class));return;
        }
        if(!"start".equals(command) && !"config".equals(command))return;
        SharedPreferences.Editor edit=prefs.edit();
        if(intent.hasExtra("compact"))edit.putBoolean("compact",intent.getBooleanExtra("compact",false));
        if(intent.hasExtra("hidden"))edit.putBoolean("hidden",intent.getBooleanExtra("hidden",false));
        if(intent.hasExtra("size"))edit.putInt("size",Math.max(11,Math.min(24,intent.getIntExtra("size",14))));
        if(intent.hasExtra("opacity"))edit.putFloat("opacity",Math.max(.35f,Math.min(.85f,intent.getFloatExtra("opacity",.8f))));
        if(intent.hasExtra("corner")){
            String corner=intent.getStringExtra("corner");
            if("top_left".equals(corner)||"top_right".equals(corner)||"bottom_left".equals(corner)||"bottom_right".equals(corner))edit.putString("corner",corner);
        }
        edit.apply();
        if("start".equals(command) || prefs.getBoolean("enabled",false))context.startForegroundService(new Intent(context,OverlayService.class));
    }
}
