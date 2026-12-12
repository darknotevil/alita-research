package com.mitv.voctest;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;

// Handles RecognizerIntent.ACTION_RECOGNIZE_SPEECH (the keyboard/app mic button).
// Records via the root daemon (saved gain/mode), returns EXTRA_RESULTS to the caller,
// which inserts the recognized text into the focused field.
public class VoiceInputActivity extends Activity {

    private TextView status;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.rgb(18, 18, 22));
        int pad = (int)(28 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        TextView mic = new TextView(this);
        mic.setText("🎙");
        mic.setTextSize(56);
        mic.setGravity(Gravity.CENTER);
        root.addView(mic);
        status = new TextView(this);
        status.setText("Слушаю… говорите");
        status.setTextSize(24);
        status.setTextColor(Color.WHITE);
        status.setGravity(Gravity.CENTER);
        root.addView(status);
        setContentView(root);

        new Thread(new Runnable() { public void run() {
            final DaemonClient.Result r = DaemonClient.request("REC 10", 40000, false);
            runOnUiThread(new Runnable() { public void run() { finishWith(r); }});
        }}).start();
    }

    private void finishWith(DaemonClient.Result r) {
        String text = (r == null || r.text == null) ? "" : r.text;
        if (text.startsWith("(")) text = "";
        if (r != null && r.error != null) {
            status.setText("Ошибка: демон недоступен");
            setResult(RESULT_CANCELED);
            finishSoon();
            return;
        }
        if (text.isEmpty()) {
            status.setText("Не распознано");
            setResult(RESULT_CANCELED);
            finishSoon();
            return;
        }
        ArrayList<String> list = new ArrayList<String>();
        list.add(text);
        Intent out = new Intent();
        out.putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, list);
        setResult(RESULT_OK, out);
        status.setText(text);
        finish();
    }

    private void finishSoon() {
        status.postDelayed(new Runnable() { public void run() { finish(); }}, 900);
    }
}
