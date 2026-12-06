package com.shaudan.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * 悬浮状态窗：既能提升进程在小米等 ROM 上的存活优先级（用户可感知），
 * 也是监控是否存活的直观指示灯——悬浮窗消失了，说明监控进程已被杀掉。
 */
public final class FloatingStatus {

    private static TextView overlayView;

    private FloatingStatus() {
    }

    public static void show(Context context) {
        Context app = context.getApplicationContext();
        new Handler(Looper.getMainLooper()).post(() -> showOnMainThread(app));
    }

    private static void showOnMainThread(Context app) {
        if (overlayView != null) return;
        if (!Settings.canDrawOverlays(app)) return;
        try {
            TextView tv = new TextView(app);
            tv.setText("🟢 闪单监控中");
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(11);
            int padH = dp(app, 8);
            int padV = dp(app, 3);
            tv.setPadding(padH, padV, padH, padV);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xCC2E7D32);
            bg.setCornerRadius(dp(app, 12));
            tv.setBackground(bg);
            tv.setAlpha(0.85f);

            WindowManager wm = app.getSystemService(WindowManager.class);
            int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = dp(app, 44);
            wm.addView(tv, lp);
            overlayView = tv;
        } catch (Exception e) {
            overlayView = null;
        }
    }

    public static void hide(Context context) {
        Context app = context.getApplicationContext();
        new Handler(Looper.getMainLooper()).post(() -> {
            if (overlayView == null) return;
            try {
                WindowManager wm = app.getSystemService(WindowManager.class);
                wm.removeView(overlayView);
            } catch (Exception ignored) {
            }
            overlayView = null;
        });
    }

    /** 在悬浮窗上短暂显示一条提示，防止 MIUI 等系统吞掉后台 Toast 导致“没反应”。 */
    public static void alert(Context context, String message) {
        Context app = context.getApplicationContext();
        new Handler(Looper.getMainLooper()).post(() -> {
            showOnMainThread(app);
            if (overlayView == null) return;
            overlayView.setText(message);
            try {
                GradientDrawable bg = (GradientDrawable) overlayView.getBackground();
                bg.setColor(0xCCB71C1C);
            } catch (Exception ignored) {
            }
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (overlayView == null) return;
                overlayView.setText("🟢 闪单监控中");
                try {
                    GradientDrawable bg = (GradientDrawable) overlayView.getBackground();
                    bg.setColor(0xCC2E7D32);
                } catch (Exception ignored) {
                }
            }, 2600L);
        });
    }

    private static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
}
