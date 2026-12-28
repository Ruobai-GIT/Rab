package dev.m0browser.test;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;
import java.util.Collections;

/** Test APK only. No microphone, audio buffers, network calls or application dependencies. */
public final class FixtureRecognitionService extends RecognitionService {
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override protected void onStartListening(Intent intent, Callback listener) {
        try {
            if (!RecognizerIntent.ACTION_RECOGNIZE_SPEECH.equals(intent.getAction()) ||
                    !RecognizerIntent.LANGUAGE_MODEL_FREE_FORM.equals(
                            intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL))) {
                listener.error(SpeechRecognizer.ERROR_CLIENT);
                return;
            }
            listener.readyForSpeech(new Bundle());
            listener.beginningOfSpeech();
        } catch (RemoteException gone) { return; }
        // The second request on the clean CI device simulates a provider whose language
        // pack is missing. The service can run in a fresh process after the first bind.
        android.content.SharedPreferences sequence = getSharedPreferences("fixture", MODE_PRIVATE);
        boolean missingLanguage = sequence.getBoolean("missing_language", false);
        sequence.edit().putBoolean("missing_language", !missingLanguage).apply();
        // Deliver the result after the framework has verified the attribution chain.
        handler.postDelayed(() -> {
            if (missingLanguage) {
                try { listener.error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE); }
                catch (RemoteException gone) { /* The browser closed the request. */ }
                return;
            }
            Bundle data = new Bundle();
            data.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,
                    new ArrayList<>(Collections.singletonList("春天的西湖")));
            try {
                listener.endOfSpeech();
                listener.results(data);
            } catch (RemoteException gone) { /* The browser closed the request. */ }
        }, 600L);
    }

    @Override protected void onStopListening(Callback listener) { }
    @Override protected void onCancel(Callback listener) { handler.removeCallbacksAndMessages(null); }
}
