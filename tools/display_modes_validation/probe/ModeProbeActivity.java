package local.mitv.displaymodes.probe;

import android.app.Activity;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import android.widget.TextView;
import java.io.FileOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/** Ordinary Window preference probe. No native/HWC/frequency or global setting call. */
public final class ModeProbeActivity extends Activity implements DisplayManager.DisplayListener {
    private final Handler handler = new Handler();
    private DisplayManager manager;
    private TextView view;
    private int requestedId = -1;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        view = new TextView(this);
        view.setTextSize(17);
        view.setPadding(24, 24, 24, 24);
        setContentView(view);
        manager = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        manager.registerDisplayListener(this, handler);
        snapshot("created");
        handle(getIntent());
    }

    @Override public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    private Display display() { return getWindowManager().getDefaultDisplay(); }

    private void handle(Intent intent) {
        // Launch without this explicit extra is observation only. Unknown IDs fail closed.
        if (intent.hasExtra("mode_id")) {
            int id = intent.getIntExtra("mode_id", -1);
            boolean known = id == 0; // Standard Window default reset, only when explicit.
            for (Display.Mode mode : display().getSupportedModes()) {
                known |= mode.getModeId() == id;
            }
            if (!known || id < 0) {
                snapshot("rejected_unknown_id");
                return;
            }
            requestedId = id;
            WindowManager.LayoutParams attributes = getWindow().getAttributes();
            attributes.preferredDisplayModeId = id;
            getWindow().setAttributes(attributes);
            snapshot("requested");
        }
        handler.postDelayed(() -> snapshot("after_500ms"), 500);
        handler.postDelayed(() -> snapshot("after_2s"), 2000);
        handler.postDelayed(() -> snapshot("after_5s"), 5000);
        handler.postDelayed(() -> snapshot("after_15s"), 15000);
    }

    private static JSONObject mode(Display.Mode mode) throws Exception {
        JSONObject data = new JSONObject();
        data.put("id", mode.getModeId());
        data.put("width", mode.getPhysicalWidth());
        data.put("height", mode.getPhysicalHeight());
        data.put("refresh_hz", mode.getRefreshRate());
        data.put("period_ns_from_api", Math.round(1e9 / mode.getRefreshRate()));
        return data;
    }

    private void snapshot(String event) {
        try {
            Display display = display();
            JSONObject data = new JSONObject();
            data.put("elapsed_ns", SystemClock.elapsedRealtimeNanos());
            data.put("event", event);
            data.put("display_id", display.getDisplayId());
            data.put("active_mode", mode(display.getMode()));
            data.put("display_refresh_hz", display.getRefreshRate());
            data.put("requested_mode_id", requestedId);
            data.put("window_preferred_mode_id", getWindow().getAttributes().preferredDisplayModeId);
            JSONArray modes = new JSONArray();
            for (Display.Mode item : display.getSupportedModes()) modes.put(mode(item));
            data.put("supported_modes", modes);
            String text = data.toString();
            Log.i("DisplayModeProbe", text);
            try (FileOutputStream stream = openFileOutput("mode-probe.jsonl", MODE_APPEND)) {
                stream.write((text + "\n").getBytes("UTF-8"));
            }
            view.setText(data.toString(2));
        } catch (Exception error) {
            Log.e("DisplayModeProbe", "snapshot failed", error);
            view.setText(error.toString());
        }
    }

    @Override public void onDisplayChanged(int id) { snapshot("display_changed_" + id); }
    @Override public void onDisplayAdded(int id) { snapshot("display_added_" + id); }
    @Override public void onDisplayRemoved(int id) { snapshot("display_removed_" + id); }
    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (manager != null) manager.unregisterDisplayListener(this);
        super.onDestroy();
    }
}
