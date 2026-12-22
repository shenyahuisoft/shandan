package com.shaudan.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import java.util.Locale;

public final class AlertSender {

    public static final String CHANNEL_ID = "order_alert";

    private AlertSender() {
    }

    public static void send(Context context, int pickup, int delivery) {
        send(context, pickup, delivery, 0);
    }

    /** 高价单：价格达到阈值且送货距离近，重点提示（可不受取货距离限制）。 */
    public static void sendHighPrice(Context context, int pickup, int delivery, int priceCents, int floor) {
        String message = describe(pickup, delivery) + "，价格" + formatPrice(priceCents);
        String title = "💰高价单！";
        if (floor > 0) {
            message = message + "，⚠️" + floor + "楼·高层无电梯";
            title = "💰高价单（高层无电梯）！";
        }
        notify(context, title, message);
        AudioAlertPlayer.startHighPrice(context.getApplicationContext(), pickup, delivery);
    }

    /** floor 大于 0 时表示高层无电梯，在提醒中特别标注。 */
    public static void send(Context context, int pickup, int delivery, int floor) {
        String message = describe(pickup, delivery);
        String title = "有新订单！";
        if (floor > 0) {
            message = message + "，⚠️" + floor + "楼·高层无电梯";
            title = "有新订单（高层无电梯）！";
        }
        notify(context, title, message);
        AudioAlertPlayer.start(context.getApplicationContext(), pickup, delivery);
    }

    /** 顺路单提醒：与设置好的希望取货/送货地址比对通过，突出顺路。priceCents 传 -1 表示非高价单。 */
    public static void sendRoute(Context context, int pickup, int delivery, int floor,
                                 int priceCents, String routeDetail) {
        sendRoute(context, pickup, delivery, floor, priceCents, routeDetail, null, null);
    }

    public static void sendRoute(Context context, int pickup, int delivery, int floor,
                                 int priceCents, String routeDetail, String deliveryAddress) {
        sendRoute(context, pickup, delivery, floor, priceCents, routeDetail, deliveryAddress, null);
    }

    public static void sendRoute(Context context, int pickup, int delivery, int floor,
                                 int priceCents, String routeDetail, String deliveryAddress,
                                 String preResolvedCommunity) {
        String message = describe(pickup, delivery);
        if (priceCents >= 0) {
            message = message + "，价格" + formatPrice(priceCents);
        }
        if (routeDetail != null && !routeDetail.isEmpty()) {
            message = message + "；顺路：" + routeDetail;
        }
        String title = priceCents >= 0 ? "💰顺路高价单！" : "🚗顺路单！";
        if (floor > 0) {
            message = message + "，⚠️" + floor + "楼·高层无电梯";
            title = priceCents >= 0 ? "💰顺路高价单（高层无电梯）！" : "🚗顺路单（高层无电梯）！";
        }
        notify(context, title, message);
        AudioAlertPlayer.startRoute(context.getApplicationContext(), pickup, delivery,
                deliveryAddress, preResolvedCommunity, floor);
    }

    private static void notify(Context context, String title, String message) {
        context.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(MainActivity.KEY_ALERT_MESSAGE, message)
                .putString(MainActivity.KEY_ALERT_TITLE, title)
                .putLong(MainActivity.KEY_ALERT_TIME, System.currentTimeMillis())
                .apply();
        ensureChannel(context);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setSilent(true)
                .setAutoCancel(true);
        try {
            NotificationManagerCompat.from(context).notify(MainActivity.ALERT_NOTIFICATION_ID, builder.build());
        } catch (SecurityException ignored) {
        }
    }

    public static String describe(int pickup, int delivery) {
        return "取货" + formatDistance(pickup) + "，送货" + formatDistance(delivery);
    }

    private static String formatDistance(int meters) {
        if (meters >= 1000) {
            return String.format(Locale.CHINA, "%.1f公里", meters / 1000.0);
        }
        return meters + "米";
    }

    private static String formatPrice(int cents) {
        if (cents % 100 == 0) {
            return (cents / 100) + "元";
        }
        return String.format(Locale.CHINA, "%.2f元", cents / 100.0);
    }

    private static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "新订单提醒",
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("符合距离条件的新订单强提醒");
        nm.createNotificationChannel(channel);
    }
}
