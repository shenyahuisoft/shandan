package com.shaudan.app;

import android.content.Context;
import android.content.Intent;
import android.icu.text.Transliterator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Locale;

/** 持续监听“抢”字；命中后回调执行自动抢单。 */
public class VoiceGrabController {

    public interface Listener {
        void onGrabCommand();
        void onNavigateCommand();
        void onBackCommand();
        void onSetRouteDeliveryCommand();
    }

    private static final String TAG = "ShaudanVoice";
    private static final long RESTART_DELAY_MS = 250L;
    private static final long GRAB_COOLDOWN_MS = 2_000L;
    /** 识别器无任何回调（含静音时的 RMS 回调）超过该时长，判定监听已死，重建识别器。 */
    private static final long RECOGNIZER_IDLE_TIMEOUT_MS = 10_000L;
    private static final long WATCHDOG_INTERVAL_MS = 4_000L;
    private static final Transliterator HAN_TO_LATIN = createHanToLatin();

    private static Transliterator createHanToLatin() {
        try {
            return Transliterator.getInstance("Han-Latin");
        } catch (Throwable e) {
            return null;
        }
    }

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private RecognitionListener recognitionListener;
    private SpeechRecognizer recognizer;
    private boolean running;
    private long lastGrabAt;
    private long lastNavigateAt;
    private long lastBackAt;
    private long lastSetRouteAt;
    private long lastVoiceActivityAt;
    private int consecutiveErrors;
    private long lastErrorAt;

    private final Runnable restartAction = new Runnable() {
        @Override
        public void run() {
            if (running) startListening();
        }
    };

    /** 监听看门狗：识别器长时间无回调说明系统语音服务已卡死，重建并重新监听。 */
    private final Runnable watchdogAction = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            long idle = System.currentTimeMillis() - lastVoiceActivityAt;
            if (idle > RECOGNIZER_IDLE_TIMEOUT_MS) {
                Log.d(TAG, "语音监听" + idle + "ms无回调，重建识别器");
                restartRecognizer();
            }
            main.postDelayed(watchdogAction, WATCHDOG_INTERVAL_MS);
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
        Log.d(TAG, "语音监听已启动");
        recognitionListener = new RecognitionListener() {
            @Override
            public void onReadyForSpeech(Bundle params) {
                consecutiveErrors = 0;
                Log.d(TAG, "语音监听就绪");
            }

            @Override
            public void onBeginningOfSpeech() {
            }

            @Override
            public void onRmsChanged(float rmsdB) {
                markActive();
            }

            @Override
            public void onBufferReceived(byte[] buffer) {
            }

            @Override
            public void onEndOfSpeech() {
            }

            @Override
            public void onError(int error) {
                markActive();
                long now = System.currentTimeMillis();
                if (now - lastErrorAt < 1200L) consecutiveErrors++;
                else consecutiveErrors = 1;
                lastErrorAt = now;
                Log.d(TAG, "语音识别错误: " + error + "（连续" + consecutiveErrors + "次）");
                if (running) {
                    if (error == 11) {
                        Log.d(TAG, "识别服务异常，重建识别器");
                        // 在识别器回调外重建，避免在 onError 内销毁自身
                        main.post(() -> restartRecognizer());
                    } else {
                        restart();
                    }
                }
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
        };
        recognizer.setRecognitionListener(recognitionListener);
        main.removeCallbacks(watchdogAction);
        main.postDelayed(watchdogAction, WATCHDOG_INTERVAL_MS);
        startListening();
    }

    private void startListening() {
        if (!running || recognizer == null) return;
        markActive();
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        try {
            recognizer.startListening(intent);
        } catch (Exception e) {
            Log.d(TAG, "启动语音监听失败: " + e);
            restart();
        }
    }

    private void handle(Bundle results, boolean isFinal) {
        markActive();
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
        for (int i = 0; i < matches.size(); i++) {
            Log.d(TAG, "候选" + i + ": " + matches.get(i));
        }
        // 部分结果与最终结果都参与匹配；只要任一候选含 qiang 拼音就触发，
        // 避免“抢”被听成同音字或候选顺序变化导致漏触发。
        if (isGrabKeyword(matches)) {
            long now = System.currentTimeMillis();
            if (now - lastGrabAt >= GRAB_COOLDOWN_MS) {
                lastGrabAt = now;
                if (listener != null) listener.onGrabCommand();
            }
        }
        // 「导航」或「跑单」→ 点击跑单中心；同样拼音容错，避免听成同音字漏触发
        if (isNavigateKeyword(matches)) {
            long now = System.currentTimeMillis();
            if (now - lastNavigateAt >= GRAB_COOLDOWN_MS) {
                lastNavigateAt = now;
                if (listener != null) listener.onNavigateCommand();
            }
        }
        // 「返回/回去」→ 返回上一页
        if (isBackKeyword(matches)) {
            long now = System.currentTimeMillis();
            if (now - lastBackAt >= GRAB_COOLDOWN_MS) {
                lastBackAt = now;
                if (listener != null) listener.onBackCommand();
            }
        }
        // 「设为顺路 / 顺路目标 / 同步顺路」→ 把当前详情页送货地址设为顺路目标
        if (isSetRouteDeliveryKeyword(matches)) {
            long now = System.currentTimeMillis();
            if (now - lastSetRouteAt >= GRAB_COOLDOWN_MS) {
                lastSetRouteAt = now;
                if (listener != null) listener.onSetRouteDeliveryCommand();
            }
        }
        if (isFinal && running) restart();
    }

    /** 任一候选命中即视为喊了“抢”。 */
    private static boolean isGrabKeyword(ArrayList<String> matches) {
        if (matches == null) return false;
        for (String text : matches) {
            if (isGrabKeyword(text)) return true;
        }
        return false;
    }

    /** 语音识别经常把「抢」听成同音字，这里按拼音 qiang 匹配，再加常见字兜底。 */
    private static boolean isGrabKeyword(String text) {
        if (text == null) return false;
        // 只匹配 qiang 音（抢/强/枪/墙/呛/腔/羌/锵），不再匹配 gan 音，避免日常说话误触发抢单。
        return text.contains("抢") || text.contains("强") || text.contains("枪")
                || text.contains("墙") || text.contains("呛") || text.contains("腔")
                || text.contains("羌") || text.contains("锵")
                || pinyinHasSyllable(text, "qiang");
    }

    /** 任一候选命中即视为喊了「导航/跑单」。 */
    private static boolean isNavigateKeyword(ArrayList<String> matches) {
        if (matches == null) return false;
        for (String text : matches) {
            if (isNavigateKeyword(text)) return true;
        }
        return false;
    }

    /** 导航/跑单命令：按拼音 daohang/paodan 匹配（道航/到航/抛单/跑蛋等），加常见字兜底。 */
    private static boolean isNavigateKeyword(String text) {
        if (text == null) return false;
        return text.contains("导航") || text.contains("跑单") || text.contains("跑蛋")
                || text.contains("报单") || text.contains("爆单")
                || pinyinContains(text, "daohang")
                || pinyinContains(text, "paodan")
                || pinyinContains(text, "baodan");
    }

    /** 任一候选命中即视为喊了「返回/回去」。 */
    private static boolean isBackKeyword(ArrayList<String> matches) {
        if (matches == null) return false;
        for (String text : matches) {
            if (isBackKeyword(text)) return true;
        }
        return false;
    }

    /** 返回命令：按拼音 fanhui/huiqu/fanghui/fanhang/houtui/huitui 匹配，加常见字兜底。 */
    private static boolean isBackKeyword(String text) {
        if (text == null) return false;
        return text.contains("返回") || text.contains("回去") || text.contains("后退")
                || text.contains("放回") || text.contains("返航") || text.contains("回退")
                || pinyinContains(text, "fanhui")
                || pinyinContains(text, "huiqu")
                || pinyinContains(text, "fanghui")
                || pinyinContains(text, "fanhang")
                || pinyinContains(text, "houtui")
                || pinyinContains(text, "huitui");
    }

    /** 任一候选命中即视为喊了「设为顺路 / 顺路目标」。 */
    private static boolean isSetRouteDeliveryKeyword(ArrayList<String> matches) {
        if (matches == null) return false;
        for (String text : matches) {
            if (isSetRouteDeliveryKeyword(text)) return true;
        }
        return false;
    }

    /** 设顺路目标命令：避免匹配单独的“顺路”，防止 TTS 播报“顺路单”自触发。 */
    private static boolean isSetRouteDeliveryKeyword(String text) {
        if (text == null) return false;
        return text.contains("设为顺路") || text.contains("设顺路") || text.contains("设置顺路")
                || text.contains("顺路目标") || text.contains("顺路地址") || text.contains("送货目标")
                || text.contains("同步顺路") || text.contains("按这单") || text.contains("设目标")
                || pinyinContains(text, "sheweishunlu")
                || pinyinContains(text, "sheshunlu")
                || pinyinContains(text, "shezhishunlu")
                || pinyinContains(text, "shunlumubiao")
                || pinyinContains(text, "shunludizhi")
                || pinyinContains(text, "songhuomubiao")
                || pinyinContains(text, "tongbushunlu")
                || pinyinContains(text, "shemubiao");
    }

    /** 双音节命令：整句转拼音后去掉声调/空格，匹配完整拼音串（「道航」→daohang）。 */
    private static boolean pinyinContains(String text, String syllable) {
        String plain = toPlainLatin(text);
        if (plain == null) return text.contains(syllable);
        return plain.replaceAll("[^a-z]", "").contains(syllable);
    }

    /** 转拼音后按音节精确匹配，避免“方案(fang-an)/单干”这类拼音字符串带 gan 但并非 gan 音节的误伤。 */
    private static boolean pinyinHasSyllable(String text, String syllable) {
        String plain = toPlainLatin(text);
        if (plain == null) return text.contains(syllable);
        for (String part : plain.split("[^a-z]+")) {
            if (part.equals(syllable)) return true;
        }
        return false;
    }

    /** 将中文转为去声调的小写拼音串，转换器不可用时返回 null。 */
    private static String toPlainLatin(String text) {
        if (HAN_TO_LATIN == null) return null;
        try {
            String latin = HAN_TO_LATIN.transliterate(text);
            return Normalizer.normalize(latin, Normalizer.Form.NFD)
                    .replaceAll("\\p{M}+", "")
                    .toLowerCase(Locale.ROOT);
        } catch (Throwable e) {
            return null;
        }
    }

    private void markActive() {
        lastVoiceActivityAt = System.currentTimeMillis();
    }

    /** 重建识别器：系统语音识别服务可能崩溃/卡死且不再回调，销毁旧实例重新监听。 */
    private void restartRecognizer() {
        try {
            if (recognizer != null) {
                recognizer.cancel();
                recognizer.destroy();
            }
        } catch (Exception ignored) {
        }
        try {
            recognizer = SpeechRecognizer.createSpeechRecognizer(appContext);
        } catch (Exception e) {
            Log.d(TAG, "重建语音识别器失败: " + e);
            restart();
            return;
        }
        if (recognitionListener != null) recognizer.setRecognitionListener(recognitionListener);
        markActive();
        startListening();
    }

    private void restart() {
        main.removeCallbacks(restartAction);
        main.postDelayed(restartAction, restartDelay());
    }

    /** 错误连续出现时逐步加大重试间隔（0.5s→8s封顶），避免识别服务异常时疯狂空转。 */
    private long restartDelay() {
        if (consecutiveErrors <= 2) return RESTART_DELAY_MS;
        long delay = 500L * (1L << Math.min(consecutiveErrors - 2, 4));
        return Math.min(delay, 8_000L);
    }

    public synchronized void stop() {
        running = false;
        main.removeCallbacks(restartAction);
        main.removeCallbacks(watchdogAction);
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
