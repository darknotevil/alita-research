package com.mitv.voctest;

import android.content.Intent;
import android.os.Bundle;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;

// Offline speech recognizer backed by the far-field-mic root daemon (Vosk RU).
// Apps using SpeechRecognizer/createSpeechRecognizer() reach this when it is set as
// the system voice_recognition_service. Fixed-duration capture with the SAVED gain/mode.
public class VocRecognitionService extends RecognitionService {

    private volatile Thread worker;

    @Override
    protected void onStartListening(Intent recognizerIntent, final Callback listener) {
        stopWorker();
        worker = new Thread(new Runnable() { public void run() {
            try {
                listener.readyForSpeech(new Bundle());
                listener.beginningOfSpeech();
                // capture + recognize via the daemon using saved gain/mode
                DaemonClient.Result r = DaemonClient.request("REC 10", 40000, true);
                listener.endOfSpeech();
                if (r.error != null) { safeError(listener, SpeechRecognizer.ERROR_NETWORK); return; }
                String text = r.text == null ? "" : r.text;
                if (text.startsWith("(")) text = ""; // daemon placeholder = no speech
                if (text.isEmpty()) { safeError(listener, SpeechRecognizer.ERROR_NO_MATCH); return; }
                Bundle b = new Bundle();
                ArrayList<String> list = new ArrayList<String>();
                list.add(text);
                b.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, list);
                float[] conf = { 1.0f };
                b.putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, conf);
                listener.results(b);
            } catch (RemoteException e) {
                // client went away
            }
        }});
        worker.start();
    }

    @Override
    protected void onCancel(Callback listener) { stopWorker(); }

    @Override
    protected void onStopListening(Callback listener) { /* fixed capture; nothing to flush */ }

    private void safeError(Callback listener, int code) {
        try { listener.error(code); } catch (RemoteException e) {}
    }

    private void stopWorker() {
        Thread t = worker; worker = null;
        if (t != null) t.interrupt();
    }
}
