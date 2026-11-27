package com.shaudan.app;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.util.ArrayList;

/** 持续监听“抢”字；命中后回调执行自动抢单。 */
public class VoiceGrabController {

    public interface Listener {
        void onGrabCommand();
    }

    private static final String TAG = "ShaudanVoice";
    private static final long RESTART_DELAY_MS = 250L;
    private static final long GRAB_COOLDOWN_MS = 2_000L;

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private SpeechRecognizer recognizer;
    private boolean running;
    private long lastGrabAt;

    private final Runnable restartAction = new Runnable() {
        @Override
        public void run() {
            if (running) startListening();
        }
    };

    public VoiceGrabController(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    public synchronized void start() {
        if (running) return;
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            Log.d(TAG, "本机语音识别不可用，无法语音抢单");
            return;
        }
        running = true;
        recognizer = SpeechRecognizer.createSpeechRecognizer(appContext);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onReadyForSpeech(Bundle params) {
            }

            @Override
            public void onBeginningOfSpeech() {
            }

            @Override
            public void onRmsChanged(float rmsdB) {
            }

            @Override
            public void onBufferReceived(byte[] buffer) {
            }

            @Override
            public void onEndOfSpeech() {
            }

            @Override
            public void onError(int error) {
                Log.d(TAG, "语音识别错误: " + error);
                if (running) restart();
            }

            @Override
            public void onResults(Bundle results) {
                handle(results, true);
            }

            @Override
            public void onPartialResults(Bundle partialResults) {
                handle(partialResults, false);
            }

            @Override
            public void onEvent(int eventType, Bundle params) {
            }
        });
        startListening();
    }

    private void startListening() {
        if (!running || recognizer == null) return;
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        try {
            recognizer.startListening(intent);
        } catch (Exception e) {
            Log.d(TAG, "启动语音监听失败: " + e);
            restart();
        }
    }

    private void handle(Bundle results, boolean isFinal) {
        ArrayList<String> matches = results == null ? null
                : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (matches == null || matches.isEmpty()) {
            if (isFinal && running) restart();
            return;
        }
        String text = matches.get(0);
        if (text == null) {
            if (isFinal && running) restart();
            return;
        }
        Log.d(TAG, "识别到: " + text + (isFinal ? "（最终）" : ""));
        if (isFinal && text.contains("抢")) {
            long now = System.currentTimeMillis();
            if (now - lastGrabAt >= GRAB_COOLDOWN_MS) {
                lastGrabAt = now;
                if (listener != null) listener.onGrabCommand();
            }
        }
        if (isFinal && running) restart();
    }

    private void restart() {
        main.removeCallbacks(restartAction);
        main.postDelayed(restartAction, RESTART_DELAY_MS);
    }

    public synchronized void stop() {
        running = false;
        main.removeCallbacks(restartAction);
        if (recognizer != null) {
            try {
                recognizer.cancel();
            } catch (Exception ignored) {
            }
            recognizer.destroy();
            recognizer = null;
        }
    }
}
