package com.probe.adbroot;

import android.app.Activity;
import android.os.Bundle;

// Invisible trigger activity. Projectivy autostart (or a manual launch) starts it,
// which clears the "stopped" flag and fires the root payload on a background thread.
// We finish() immediately so nothing is shown on screen and we return to the launcher;
// the Probe thread keeps running in the (now background) process until boot.sh
// completes and probe.log is written.
public class MainActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Probe.fire(getApplicationContext(), "AUTOSTART");
        finish();
    }
}
