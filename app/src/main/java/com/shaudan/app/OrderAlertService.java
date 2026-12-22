package com.shaudan.app;

import android.app.Notification;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class OrderAlertService extends NotificationListenerService {

    private static final String TAG = "Shaudan";
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        if (!prefs.getBoolean(MainActivity.KEY_STARTED, false)) return;
        if (!isTargetApp(sbn.getPackageName())) return;

        String text = extractText(sbn);
        if (text.isEmpty()) return;

        executor.execute(() -> OrderEvaluator.get(this).evaluateCard(
                text, new ArrayList<>(), null, 0, prefs, "通知订单",
                msg -> Log.d(TAG, msg)));
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        executor.shutdown();
    }

    private boolean isTargetApp(String pkg) {
        if (pkg == null) return false;
        if (pkg.contains("fengniao") || pkg.contains("ele")) return true;
        try {
            ApplicationInfo info = getPackageManager().getApplicationInfo(pkg, 0);
            return String.valueOf(getPackageManager().getApplicationLabel(info)).contains("蜂鸟");
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private String extractText(StatusBarNotification sbn) {
        Bundle extras = sbn.getNotification().extras;
        StringBuilder sb = new StringBuilder();
        if (extras != null) {
            append(sb, extras.getCharSequence(Notification.EXTRA_TITLE));
            append(sb, extras.getCharSequence(Notification.EXTRA_TEXT));
            append(sb, extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
            append(sb, extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        }
        return sb.toString();
    }

    private void append(StringBuilder sb, CharSequence text) {
        if (text != null) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(text);
        }
    }
}
