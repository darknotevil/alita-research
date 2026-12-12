package com.probe.adbroot;

import android.accessibilityservice.AccessibilityService;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/**
 * Boot-survival trigger. The system binds every enabled AccessibilityService at
 * boot regardless of the app's "stopped" flag (which com.mediatek.tv.agent sets on
 * user apps, killing plain BOOT_COMPLETED delivery). onServiceConnected fires once
 * per boot -> we run the root payload. This service requests NO key-event filtering,
 * so it does not touch volume-key auto-repeat.
 */
public class BootA11yService extends AccessibilityService {
    @Override
    protected void onServiceConnected() {
        Log.i(Probe.TAG, "a11y onServiceConnected -> firing payload");
        Probe.fire(getApplicationContext(), "A11Y");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }
}
