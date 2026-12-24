package com.shaudan.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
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
 * 也是监控是否存活的直观指示灯——在蜂鸟订单详情页时会切换为可点击的「设为顺路送货」快捷按钮。
 */
public final class FloatingStatus {

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static TextView overlayView;
    private static WindowManager.LayoutParams overlayParams;
    private static TextView badgeView;
    private static Context appContext;
    private static boolean actionMode;
    private static boolean grabToggleMode;
    private static boolean grabRefreshEnabled;
    private static String actionText = "📌 设为顺路送货";
    private static Runnable actionCallback;
    private static final Runnable resetRunnable = FloatingStatus::applyIdleOrActionAppearance;
    private static final Runnable hideBadgeRunnable = FloatingStatus::removeBadgeOnMainThread;

    private FloatingStatus() {
    }

    public static void show(Context context) {
        Context app = context.getApplicationContext();
        mainHandler.post(() -> showOnMainThread(app));
    }

    private static void showOnMainThread(Context app) {
        appContext = app;
        if (overlayView != null) return;
        if (!Settings.canDrawOverlays(app)) return;
        try {
            TextView tv = new TextView(app);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(app, 12));
            tv.setBackground(bg);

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
            overlayParams = lp;
            applyIdleOrActionAppearance();
        } catch (Exception e) {
            overlayView = null;
            overlayParams = null;
        }
    }

    /** 切换详情页快捷按钮状态：在订单详情页时可点击，离开后恢复不可穿透的监控指示条。 */
    public static void setDetailAction(Context context, boolean visible, Runnable onClick) {
        setDetailAction(context, visible, "📌 设为顺路送货", onClick);
    }

    /** 切换详情页快捷按钮状态，支持按页面类型显示不同文案（如待取货/待送达）。 */
    public static void setDetailAction(Context context, boolean visible, String label, Runnable onClick) {
        Context app = context.getApplicationContext();
        String targetLabel = (label == null || label.isEmpty()) ? "📌 设为顺路送货" : label;
        mainHandler.post(() -> {
            if (visible == actionMode && !grabToggleMode
                    && (!visible || targetLabel.equals(actionText)) && overlayView != null) {
                actionCallback = visible ? onClick : null;
                return;
            }
            actionMode = visible;
            grabToggleMode = false;
            actionText = targetLabel;
            actionCallback = visible ? onClick : null;
            if (overlayView == null) {
                showOnMainThread(app);
            }
            if (overlayView == null || overlayParams == null) return;
            overlayParams.flags = visible
                    ? WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    : (WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            try {
                WindowManager wm = app.getSystemService(WindowManager.class);
                wm.updateViewLayout(overlayView, overlayParams);
            } catch (Exception ignored) {
            }
            mainHandler.removeCallbacks(resetRunnable);
            applyIdleOrActionAppearance();
        });
    }

    /** 待抢单列表页快捷开关：点击即可在蜂鸟页面内直接开启/暂停自动刷新。 */
    public static void setGrabRefreshToggle(Context context, boolean visible,
                                            boolean refreshEnabled, Runnable onToggle) {
        Context app = context.getApplicationContext();
        mainHandler.post(() -> {
            if (visible == grabToggleMode && !actionMode
                    && (!visible || refreshEnabled == grabRefreshEnabled)
                    && overlayView != null) {
                actionCallback = visible ? onToggle : null;
                return;
            }
            actionMode = false;
            grabToggleMode = visible;
            grabRefreshEnabled = refreshEnabled;
            actionCallback = visible ? onToggle : null;
            if (overlayView == null) {
                showOnMainThread(app);
            }
            if (overlayView == null || overlayParams == null) return;
            overlayParams.flags = visible
                    ? WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    : (WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            try {
                WindowManager wm = app.getSystemService(WindowManager.class);
                wm.updateViewLayout(overlayView, overlayParams);
            } catch (Exception ignored) {
            }
            mainHandler.removeCallbacks(resetRunnable);
            applyIdleOrActionAppearance();
        });
    }

    private static void applyIdleOrActionAppearance() {
        if (overlayView == null || appContext == null) return;
        overlayView.setTextColor(Color.WHITE);
        if (actionMode) {
            overlayView.setText(actionText);
            overlayView.setTextSize(13);
            overlayView.setTypeface(null, Typeface.BOLD);
            overlayView.setPadding(dp(appContext, 14), dp(appContext, 7),
                    dp(appContext, 14), dp(appContext, 7));
            setBgColor(0xEE1976D2);
            overlayView.setAlpha(0.95f);
            overlayView.setOnClickListener(v -> {
                if (actionCallback != null) actionCallback.run();
            });
        } else if (grabToggleMode) {
            overlayView.setText(grabRefreshEnabled ? "⏸ 关闭自动刷新" : "🔄 打开自动刷新");
            overlayView.setTextSize(12);
            overlayView.setTypeface(null, Typeface.BOLD);
            overlayView.setPadding(dp(appContext, 12), dp(appContext, 5),
                    dp(appContext, 12), dp(appContext, 5));
            setBgColor(grabRefreshEnabled ? 0xCC2E7D32 : 0xEEF57C00);
            overlayView.setAlpha(0.92f);
            overlayView.setOnClickListener(v -> {
                if (actionCallback != null) actionCallback.run();
            });
        } else {
            overlayView.setText("🟢 闪单监控中");
            overlayView.setTextSize(11);
            overlayView.setTypeface(null, Typeface.NORMAL);
            overlayView.setPadding(dp(appContext, 8), dp(appContext, 3),
                    dp(appContext, 8), dp(appContext, 3));
            setBgColor(0xCC2E7D32);
            overlayView.setAlpha(0.85f);
            overlayView.setOnClickListener(null);
        }
    }

    private static void setBgColor(int color) {
        if (overlayView == null) return;
        try {
            GradientDrawable bg = (GradientDrawable) overlayView.getBackground();
            bg.setColor(color);
        } catch (Exception ignored) {
        }
    }

    public static void hide(Context context) {
        Context app = context.getApplicationContext();
        mainHandler.post(() -> {
            mainHandler.removeCallbacks(resetRunnable);
            mainHandler.removeCallbacks(hideBadgeRunnable);
            removeBadgeOnMainThread();
            actionMode = false;
            grabToggleMode = false;
            actionCallback = null;
            if (overlayView == null) return;
            try {
                WindowManager wm = app.getSystemService(WindowManager.class);
                wm.removeView(overlayView);
            } catch (Exception ignored) {
            }
            overlayView = null;
            overlayParams = null;
        });
    }

    /** 方案C：顶部横幅显示第几单+送往哪里，同时在对应订单卡右上角贴“🚗 顺路”角标（均点击穿透）。 */
    public static void showRouteOverlay(Context context, String bannerText, int cardTopPx) {
        showRouteOverlay(context, bannerText, cardTopPx, 0);
    }

    /** 顺路单顶部横幅与卡片角标；noElevatorFloor > 0 时改为醒目橙红色并标注“高层无电梯”。 */
    public static void showRouteOverlay(Context context, String bannerText, int cardTopPx, int noElevatorFloor) {
        Context app = context.getApplicationContext();
        int bannerBg = noElevatorFloor > 0 ? 0xEEBF360C : 0xEE1B5E20;
        showFeedback(app, bannerText, bannerBg, 12_000L);
        mainHandler.post(() -> {
            mainHandler.removeCallbacks(hideBadgeRunnable);
            removeBadgeOnMainThread();
            if (cardTopPx <= 0 || !Settings.canDrawOverlays(app)) return;
            try {
                TextView tv = new TextView(app);
                tv.setText(noElevatorFloor > 0 ? "⚠️ 无电梯 " + noElevatorFloor + "楼" : "🚗 顺路");
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(12);
                tv.setTypeface(null, Typeface.BOLD);
                tv.setPadding(dp(app, 10), dp(app, 4), dp(app, 10), dp(app, 4));
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(noElevatorFloor > 0 ? 0xEEE65100 : 0xEE2E7D32);
                bg.setCornerRadius(dp(app, 10));
                tv.setBackground(bg);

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
                lp.gravity = Gravity.TOP | Gravity.END;
                lp.x = dp(app, 16);
                lp.y = Math.max(dp(app, 80), cardTopPx - dp(app, 6));
                wm.addView(tv, lp);
                badgeView = tv;
                mainHandler.postDelayed(hideBadgeRunnable, 12_000L);
            } catch (Exception ignored) {
                badgeView = null;
            }
        });
    }

    public static void hideRouteBadge(Context context) {
        mainHandler.post(() -> {
            mainHandler.removeCallbacks(hideBadgeRunnable);
            removeBadgeOnMainThread();
        });
    }

    private static void removeBadgeOnMainThread() {
        if (badgeView == null || appContext == null) return;
        try {
            WindowManager wm = appContext.getSystemService(WindowManager.class);
            wm.removeView(badgeView);
        } catch (Exception ignored) {
        }
        badgeView = null;
    }

    /** 普通单/高价单命中“无电梯小区≥6楼”时在顶部弹出醒目橙红提示。 */
    public static void showHighFloorOverlay(Context context, String bannerText) {
        showFeedback(context, bannerText, 0xEEBF360C, 8_000L);
    }

    /** 在悬浮窗上短暂显示一条提示，防止 MIUI 等系统吞掉后台 Toast 导致“没反应”。 */
    public static void alert(Context context, String message) {
        showFeedback(context, message, 0xCCB71C1C, 2600L);
    }

    /** 在悬浮窗上显示反馈文案与背景色；durationMs <= 0 时保持显示直到下次刷新或重置。 */
    public static void showFeedback(Context context, String message, int bgColor, long durationMs) {
        Context app = context.getApplicationContext();
        mainHandler.post(() -> {
            mainHandler.removeCallbacks(resetRunnable);
            showOnMainThread(app);
            if (overlayView == null) return;
            overlayView.setText(message);
            overlayView.setTextSize(12);
            overlayView.setTypeface(null, Typeface.BOLD);
            overlayView.setPadding(dp(app, 12), dp(app, 5), dp(app, 12), dp(app, 5));
            setBgColor(bgColor);
            overlayView.setAlpha(0.95f);
            if (durationMs > 0) {
                mainHandler.postDelayed(resetRunnable, durationMs);
            }
        });
    }

    private static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
}
