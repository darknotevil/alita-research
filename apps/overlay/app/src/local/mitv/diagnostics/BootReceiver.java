package local.mitv.diagnostics;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** Explicit opt-in; installation and updates never silently enable this HUD. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent){
        if(intent==null)return;
        String action=intent.getAction();
        if(!Intent.ACTION_BOOT_COMPLETED.equals(action)&&!Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))return;
        SharedPreferences prefs=context.getSharedPreferences(OverlayService.PREFS,Context.MODE_PRIVATE);
        if(prefs.getBoolean("autostart",false)&&prefs.getBoolean("enabled",false)){
            try{context.startForegroundService(new Intent(context,OverlayService.class));}
            catch(RuntimeException e){android.util.Log.w(OverlayService.TAG,"Autostart unavailable",e);}
        }
    }
}
