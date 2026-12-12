package com.probe.adbroot;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class Probe {
    public static final String TAG = "ADBPROBE";

    // Runs, as root (su), the user-editable script. Underlying real path of
    // /sdcard/adbroot/boot.sh is /data/media/0/adbroot/boot.sh (root-readable).
    // The whole thing is one arg to `su 0 sh -c '...'` — no single quotes inside.
    static final String CMD =
        "su 0 sh -c '" +
        "echo runner_uid=$(id -u) ctx=$(cat /proc/self/attr/current 2>/dev/null); " +
        "S=/data/media/0/adbroot/boot.sh; " +
        "if [ -f \"$S\" ]; then echo RUN $S; sh \"$S\" 2>&1; else echo NO_SCRIPT $S; fi" +
        "'";

    public static void fire(final Context ctx, final String source) {
        new Thread(new Runnable() {
            public void run() {
                String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
                String head = "===== " + ts + " trigger=" + source + " =====";
                Log.i(TAG, head);
                String res = AdbClient.shell("127.0.0.1", 5555, CMD);
                Log.i(TAG, "trigger=" + source + " ->\n" + res);
                append(ctx, head + "\n" + res + "\n");
            }
        }, "adbprobe-" + source).start();
    }

    static void append(Context ctx, String text) {
        try {
            File f = new File(ctx.getFilesDir(), "probe.log");
            FileOutputStream fos = new FileOutputStream(f, true);
            fos.write(text.getBytes("UTF-8"));
            fos.close();
        } catch (Exception e) { Log.e(TAG, "append fail", e); }
    }
}
