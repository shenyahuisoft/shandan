package com.shaudan.app;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

public final class AudioAlertPlayer {

    private static final long VIBRATION_STOP_MS = 10_000;

    private static Context appContext;
    private static MediaPlayer mediaPlayer;
    private static Vibrator vibrator;
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final Runnable stopAction = AudioAlertPlayer::stop;

    private AudioAlertPlayer() {
    }

    public static synchronized void start(Context context, int pickup, int delivery) {
        appContext = context.getApplicationContext();
        handler.removeCallbacks(stopAction);
        playAlertSound();
        startVibration();
        handler.postDelayed(stopAction, VIBRATION_STOP_MS);
    }

    /** 高价单使用更强烈、更长的震动提醒。 */
    public static synchronized void startHighPrice(Context context, int pickup, int delivery) {
        appContext = context.getApplicationContext();
        handler.removeCallbacks(stopAction);
        playAlertSound();
        startStrongVibration();
        handler.postDelayed(stopAction, VIBRATION_STOP_MS);
    }

    public static synchronized void stop() {
        releasePlayer();
        cancelVibration();
    }

    private static void playAlertSound() {
        releasePlayer();
        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            AssetFileDescriptor afd = appContext.getResources().openRawResourceFd(R.raw.alert_haodan);
            mediaPlayer.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            mediaPlayer.prepare();
            int volumePercent = appContext.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
                    .getInt(MainActivity.KEY_ALERT_VOLUME_PERCENT, MainActivity.DEFAULT_ALERT_VOLUME_PERCENT);
            float volume = volumePercent / 100f;
            mediaPlayer.setVolume(volume, volume);
            mediaPlayer.start();
        } catch (Exception e) {
            releasePlayer();
        }
    }

    private static void releasePlayer() {
        if (mediaPlayer != null) {
            try {
                mediaPlayer.stop();
            } catch (Exception ignored) {
            }
            mediaPlayer.release();
            mediaPlayer = null;
        }
    }

    private static void startVibration() {
        cancelVibration();
        vibrator = getVibrator();
        if (vibrator == null) return;
        long[] pattern = {0, 800, 400, 800, 400};
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0));
    }

    private static void startStrongVibration() {
        cancelVibration();
        vibrator = getVibrator();
        if (vibrator == null) return;
        long[] pattern = {0, 1000, 300, 1000, 300, 1000, 300};
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0));
    }

    private static void cancelVibration() {
        if (vibrator != null) {
            vibrator.cancel();
            vibrator = null;
        }
    }

    private static Vibrator getVibrator() {
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager manager = (VibratorManager) appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            return manager != null ? manager.getDefaultVibrator() : null;
        }
        return (Vibrator) appContext.getSystemService(Context.VIBRATOR_SERVICE);
    }
}
