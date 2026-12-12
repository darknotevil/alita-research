package com.mitv.voctest;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

// Tuner + test UI for the far-field-mic pipeline. All "saved" sliders persist to the daemon
// (SAVE) and drive the mic-button path (REC); the test Record button uses gain+testSecs+mode.
// Fully D-pad navigable: up/down between rows, left/right adjusts the focused slider, which is
// highlighted brightly.
public class MainActivity extends Activity {

    static final int SR = DaemonClient.SR;
    static final int NORMAL_LABEL = Color.rgb(150, 210, 175);
    static final int FOCUS_LABEL  = Color.rgb(255, 235, 130);
    static final int FOCUS_BG     = Color.rgb(46, 46, 62);
    static final int SECTION_COL  = Color.rgb(120, 170, 255);

    interface Fmt { String fmt(int v); }
    interface Cb  { void on(int v); }
    static class Slider { int value; TextView label; SeekBar bar; }

    // saved settings
    Slider gain, mode, capmode, fixedSecs, vadMax, vadSil, vadThresh;
    // test-only
    Slider testSecs;
    Button recBtn, playBtn, saveBtn;
    TextView resultTv, levelTv, statusTv;
    byte[] lastPcm = null;

    static String modeName(int m) {
        if (m == 0) return "нет (сырой)";
        if (m == 1) return "шумодав";
        return "шумодав + авто-громкость";
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.rgb(18, 18, 22));
        scroll.addView(root);

        root.addView(title("Тест дальнего микрофона"));

        root.addView(section("Настройки распознавания (сохраняются)"));
        gain = addSlider(root, 1, 200, 1, 100, new Fmt(){ public String fmt(int v){ return "Усиление: " + v; }}, null);
        mode = addSlider(root, 0, 2, 1, 1, new Fmt(){ public String fmt(int v){ return "Обработка звука: " + modeName(v); }}, null);
        capmode = addSlider(root, 0, 1, 1, 0, new Fmt(){ public String fmt(int v){ return "Режим записи: " + (v==0 ? "VAD (по голосу)" : "Фиксированный"); }}, null);
        fixedSecs = addSlider(root, 1, 15, 1, 3, new Fmt(){ public String fmt(int v){ return "Фикс. длительность: " + v + " сек"; }}, null);
        vadMax = addSlider(root, 3, 15, 1, 10, new Fmt(){ public String fmt(int v){ return "VAD: макс. длительность: " + v + " сек"; }}, null);
        vadSil = addSlider(root, 200, 2000, 100, 700, new Fmt(){ public String fmt(int v){ return "VAD: хвост тишины: " + v + " мс"; }}, null);
        vadThresh = addSlider(root, 2, 8, 1, 4, new Fmt(){ public String fmt(int v){ return "VAD: порог речи: ×" + v + " (выше = нужен громче голос)"; }}, null);

        saveBtn = button("💾 СОХРАНИТЬ (для кнопки микрофона)");
        saveBtn.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ saveSettings(); }});
        root.addView(saveBtn);

        root.addView(section("Тест записи (эта кнопка, не микрофон пульта)"));
        testSecs = addSlider(root, 1, 15, 1, 5, new Fmt(){ public String fmt(int v){ return "Тест: длительность записи: " + v + " сек"; }}, null);

        recBtn = button("● ЗАПИСЬ И РАСПОЗНАВАНИЕ");
        recBtn.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ startRecognize(); }});
        root.addView(recBtn);

        playBtn = button("▶ ВОСПРОИЗВЕСТИ ЗАПИСЬ");
        playBtn.setEnabled(false);
        playBtn.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ playLast(); }});
        root.addView(playBtn);

        root.addView(smallLabel("Распознанный текст:"));
        resultTv = new TextView(this);
        resultTv.setTextSize(30);
        resultTv.setTextColor(Color.WHITE);
        resultTv.setPadding(dp(12), dp(12), dp(12), dp(12));
        resultTv.setBackgroundColor(Color.rgb(32, 32, 40));
        resultTv.setMinHeight(dp(84));
        resultTv.setText("—");
        root.addView(resultTv);

        levelTv = body("Уровень сигнала: —"); levelTv.setTextColor(Color.rgb(180,180,120)); root.addView(levelTv);
        statusTv = body("Демон: " + DaemonClient.HOST + ":" + DaemonClient.PORT); statusTv.setTextColor(Color.rgb(150,150,160)); statusTv.setTextSize(14); root.addView(statusTv);

        setContentView(scroll);
        gain.bar.requestFocus();
    }

    // ---- a labeled, focus-highlighted, D-pad-adjustable slider ----
    Slider addSlider(LinearLayout root, final int min, int max, final int step, int val, final Fmt fmt, final Cb cb) {
        final Slider s = new Slider(); s.value = val;
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(6), dp(10), dp(8));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(4); box.setLayoutParams(bp);
        final TextView label = new TextView(this);
        label.setTextSize(18); label.setTextColor(NORMAL_LABEL); label.setText(fmt.fmt(val));
        box.addView(label); s.label = label;
        final SeekBar bar = new SeekBar(this);
        bar.setMax((max - min) / step); bar.setProgress((val - min) / step);
        bar.setPadding(dp(6), dp(14), dp(6), dp(14));
        box.addView(bar); s.bar = bar;
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean u) { s.value = min + p * step; label.setText(fmt.fmt(s.value)); if (cb != null) cb.on(s.value); }
            public void onStartTrackingTouch(SeekBar sb) {}
            public void onStopTrackingTouch(SeekBar sb) {}
        });
        bar.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean f) {
                box.setBackgroundColor(f ? FOCUS_BG : Color.TRANSPARENT);
                label.setTextColor(f ? FOCUS_LABEL : NORMAL_LABEL);
                label.setTypeface(null, f ? Typeface.BOLD : Typeface.NORMAL);
                label.setTextSize(f ? 20 : 18);
            }
        });
        root.addView(box);
        return s;
    }

    void saveSettings() {
        final int g = gain.value, m = mode.value, cap = capmode.value, fx = fixedSecs.value,
                  vm = vadMax.value, vs = vadSil.value, vt = vadThresh.value;
        saveBtn.setEnabled(false); statusTv.setText("Сохранение…");
        new Thread(new Runnable(){ public void run(){
            final DaemonClient.Result r = DaemonClient.request("SAVE " + g + " " + m + " " + cap + " " + fx + " " + vm + " " + vs + " " + vt, 8000, false);
            runOnUiThread(new Runnable(){ public void run(){
                saveBtn.setEnabled(true);
                if (r.error != null) statusTv.setText("Ошибка сохранения: " + r.error);
                else statusTv.setText("Сохранено. Кнопка микрофона: " + (cap==0 ? ("VAD, порог ×"+vt+", хвост "+vs+"мс, макс "+vm+"с") : ("фикс "+fx+"с")) + ", усиление " + g + ", " + modeName(m) + ".");
            }});
        }}).start();
    }

    void startRecognize() {
        final int g = gain.value, s = testSecs.value, md = mode.value;
        recBtn.setEnabled(false); playBtn.setEnabled(false);
        recBtn.setText("● Запись " + s + " сек…"); resultTv.setText("…");
        levelTv.setText("Уровень сигнала: …"); statusTv.setText("Говорите сейчас (" + s + " сек)…");
        new Thread(new Runnable(){ public void run(){
            final DaemonClient.Result r = DaemonClient.request(g + " " + s + " " + md, (s + 30) * 1000, true);
            runOnUiThread(new Runnable(){ public void run(){
                recBtn.setEnabled(true); recBtn.setText("● ЗАПИСЬ И РАСПОЗНАВАНИЕ"); recBtn.requestFocus();
                if (r.error != null) { resultTv.setText("—"); levelTv.setText("Уровень сигнала: —"); statusTv.setText("Ошибка демона: " + r.error); return; }
                lastPcm = r.pcm;
                String t = r.text == null ? "" : r.text;
                resultTv.setText(t.isEmpty() ? "(пусто)" : t);
                levelTv.setText("Уровень сигнала: " + r.level + "   (мало — поднимите усиление; ~32000 — клиппинг)");
                playBtn.setEnabled(r.pcm != null && r.pcm.length > 0);
                int ms = r.pcm == null ? 0 : (r.pcm.length / 2) * 1000 / SR;
                statusTv.setText("Готово. Усиление " + g + ", " + s + " сек, " + modeName(md) + ", записано " + (ms / 1000.0) + " с.");
            }});
        }}).start();
    }

    void playLast() {
        final byte[] pcm = lastPcm; if (pcm == null || pcm.length == 0) return;
        playBtn.setEnabled(false); playBtn.setText("▶ Воспроизведение…");
        new Thread(new Runnable(){ public void run(){
            AudioTrack at = null;
            try {
                int minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                at = new AudioTrack(AudioManager.STREAM_MUSIC, SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minBuf, pcm.length), AudioTrack.MODE_STREAM);
                at.play();
                int off = 0; while (off < pcm.length) { int w = at.write(pcm, off, pcm.length - off); if (w <= 0) break; off += w; }
                Thread.sleep((pcm.length / 2) * 1000L / SR + 200);
            } catch (Exception e) {
            } finally { if (at != null) try { at.stop(); at.release(); } catch (Exception e) {} }
            runOnUiThread(new Runnable(){ public void run(){ playBtn.setEnabled(true); playBtn.setText("▶ ВОСПРОИЗВЕСТИ ЗАПИСЬ"); }});
        }}).start();
    }

    // ---- view helpers ----
    Button button(String t) {
        Button btn = new Button(this); btn.setText(t); btn.setTextSize(19); btn.setAllCaps(false);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(12); p.bottomMargin = dp(4); btn.setLayoutParams(p);
        final Button fb = btn;
        btn.setOnFocusChangeListener(new View.OnFocusChangeListener(){ public void onFocusChange(View v, boolean f){ fb.setTextColor(f ? Color.rgb(20,20,20) : Color.WHITE); }});
        return btn;
    }
    int dp(int v) { return (int)(v * getResources().getDisplayMetrics().density); }
    TextView title(String t) { TextView tv=new TextView(this); tv.setText(t); tv.setTextSize(27); tv.setTextColor(Color.WHITE); tv.setPadding(0,0,0,dp(10)); return tv; }
    TextView section(String t) { TextView tv=new TextView(this); tv.setText(t); tv.setTextSize(15); tv.setTextColor(SECTION_COL); tv.setTypeface(null,Typeface.BOLD); tv.setPadding(0,dp(16),0,dp(4)); return tv; }
    TextView body(String t) { TextView tv=new TextView(this); tv.setText(t); tv.setTextSize(17); tv.setTextColor(Color.LTGRAY); tv.setPadding(0,dp(10),0,dp(4)); return tv; }
    TextView smallLabel(String t) { TextView tv=new TextView(this); tv.setText(t); tv.setTextSize(15); tv.setTextColor(Color.rgb(150,150,160)); tv.setPadding(0,dp(14),0,dp(4)); return tv; }
}
