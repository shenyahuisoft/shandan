package com.shaudan.app;

import android.app.Notification;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;



public class OrderAlertService extends NotificationListenerService {

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        if (!prefs.getBoolean(MainActivity.KEY_STARTED, false)) return;
        if (!isTargetApp(sbn.getPackageName())) return;

        String text = extractText(sbn);
        if (text.isEmpty()) return;

        int[] card = OrderParser.parseFirstCard(text);
        if (card == null) return;
        int priceCents = OrderParser.parsePrice(text);
        int pickupLimit = prefs.getInt(MainActivity.KEY_PICKUP_THRESHOLD, MainActivity.DEFAULT_PICKUP_THRESHOLD);
        int deliveryLimit = prefs.getInt(MainActivity.KEY_DELIVERY_THRESHOLD, MainActivity.DEFAULT_DELIVERY_THRESHOLD);
        int highPriceFen = prefs.getInt(MainActivity.KEY_HIGH_PRICE_THRESHOLD_FEN, MainActivity.DEFAULT_HIGH_PRICE_FEN);
        if (card[1] > deliveryLimit) return;
        boolean withinPickup = card[0] <= pickupLimit;
        boolean highPrice = priceCents >= 0 && priceCents >= highPriceFen;
        if (!withinPickup && !highPrice) return;
        if (highPrice) {
            AlertSender.sendHighPrice(this, card[0], card[1], priceCents, 0);
        } else {
            AlertSender.send(this, card[0], card[1]);
        }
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
