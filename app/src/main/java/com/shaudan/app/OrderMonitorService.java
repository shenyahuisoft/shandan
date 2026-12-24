package com.shaudan.app;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.graphics.Rect;
import android.graphics.Path;
import android.content.Intent;
import android.util.Log;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

public class OrderMonitorService extends AccessibilityService {

    private static final String TAG = "Shaudan";
    public static volatile OrderMonitorService instance;
    private static final long DEBOUNCE_MS = 80;
    private static final int MAX_TEXT_LENGTH = 8000;
    private static final int MAX_DEPTH = 60;
    private static final long POLL_INTERVAL_MS = 1_500;
    /** 自动刷新间隔随机取值，避免固定频率触发风控；区间在界面设置，默认 4~20 秒。 */
    /** 有新订单提醒后，暂停自动刷新这么久，把屏幕留给用户点抢单。 */
    private static final long AUTO_REFRESH_PAUSE_AFTER_ALERT_MS = 10_000;
    /** 屏幕内容刚变化时先不刷新，等它稳定下来。 */
    private static final long STABLE_BEFORE_REFRESH_MS = 1_200;
    /** 手指离开屏幕后，再等这么久才允许自动刷新。 */
    private static final long USER_TOUCH_COOLDOWN_MS = 2_000;
    private static final String ACTIVE_TAB = "待抢单";
    private static final String[] TAB_LABELS = {"待抢单", "待取货", "待送达", "已送达", "已取消", "全部"};
    /** 已接单任务页的特征词：出现这些词说明不是待抢单列表，禁止自动刷新。 */
    private static final String[] TASK_MARKERS = {"订单号", "去取货", "去送达", "确认送达", "开始配送", "上报异常", "联系商家", "导航", "地图", "定位"};
    private static final int FOREGROUND_NOTIFICATION_ID = 1002;
    private static final int WATCHDOG_REQUEST_CODE = 1003;
    private static final long WATCHDOG_INTERVAL_MS = 15 * 60 * 1000L;
    private static final String CHANNEL_MONITOR = "monitor_status";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Runnable pendingCheck = this::processScreen;
    private final Runnable periodicScan = new Runnable() {
        @Override
        public void run() {
            processScreen();
            maybeAutoRefresh();
            mainHandler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    private final StringBuilder textBuilder = new StringBuilder();
    private final List<Integer> charTops = new ArrayList<>();
    private final List<OrderParser.ScreenTextSpan> screenTextSpans = new ArrayList<>();
    /** 匹配按钮文字：抢2单 / 抢3单 等合单按钮。 */
    private static final java.util.regex.Pattern GRAB_MULTI_BUTTON =
            java.util.regex.Pattern.compile("抢\\d+单");
    /** 匹配纯距离节点（如 "814\nm"、"2.3\nkm"、"650m"）。 */
    private static final java.util.regex.Pattern DISTANCE_NODE =
            java.util.regex.Pattern.compile("\\d+(?:\\.\\d+)?\\s*(?:km|公里|千米|米|m)", java.util.regex.Pattern.CASE_INSENSITIVE);
    private final List<Rect> tabBarCandidates = new ArrayList<>();
    /** 选中 tab 的下划指示条候选。 */
    private final List<Rect> tabIndicatorCandidates = new ArrayList<>();
    private String selectedTab;
    private boolean hasGrabButton;
    private boolean hasRefreshButton;
    private boolean hasTaskMarker;
    private boolean hasTimeWindow;
    private boolean hasDistanceKm;
    /** 记住当前在哪个 tab（0=待抢单 1=待取货 2=待送达，按蜂鸟底部tab从左到右）。 */
    private int lastTabPosition = -1;
    private int tabBarTop = -1;
    private int tabBarBottom = -1;
    private VoiceGrabController voiceGrabController;

    private volatile long lastRefreshAt;
    private volatile long nextRefreshAt;
    private volatile long lastScreenChangedAt;
    private volatile long lastUserTouchAt;
    private volatile long lastGrabClickAt;
    private volatile boolean userTouching;
    private volatile boolean onActiveOrderList;
    private String lastScreenFingerprint;
    private boolean baselineReady;
    public static volatile boolean baselineDirty;
    /** 顺路偏好设置变更（保存/清除）后置为 true，清空顺路过滤去重记录。 */
    public static volatile boolean routePrefsDirty;
    private String lastPollState;

    private void pollLog(String state) {
        if (state.equals(lastPollState)) return;
        lastPollState = state;
        Log.d(TAG, state);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        AudioAlertPlayer.initTts(this);
        mainHandler.postDelayed(periodicScan, POLL_INTERVAL_MS);
    }

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        startMonitorForeground();
        FloatingStatus.show(this);
        scheduleWatchdog();
        applyVoiceGrabState(getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE)
                .getBoolean(MainActivity.KEY_VOICE_GRAB, MainActivity.DEFAULT_VOICE_GRAB));
    }

    /** 前台服务 + 常驻低优先级通知，避免小米等 ROM 杀掉后台监控进程。 */
    private void startMonitorForeground() {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (Build.VERSION.SDK_INT >= 26 && nm != null
                    && nm.getNotificationChannel(CHANNEL_MONITOR) == null) {
                NotificationChannel channel = new NotificationChannel(CHANNEL_MONITOR, "监控保活",
                        NotificationManager.IMPORTANCE_MIN);
                channel.setDescription("保持闪单监控后台运行");
                channel.setShowBadge(false);
                nm.createNotificationChannel(channel);
            }
            NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_MONITOR)
                    .setSmallIcon(R.drawable.ic_launcher)
                    .setContentTitle("闪单监控运行中")
                    .setContentText("保持后台运行，请勿强制停止")
                    .setOngoing(true)
                    .setPriority(NotificationCompat.PRIORITY_MIN);
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(FOREGROUND_NOTIFICATION_ID, builder.build(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(FOREGROUND_NOTIFICATION_ID, builder.build());
            }
        } catch (Exception e) {
            Log.d(TAG, "前台服务启动失败: " + e);
        }
    }

    private void scheduleWatchdog() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = PendingIntent.getBroadcast(this, WATCHDOG_REQUEST_CODE,
                    new Intent(this, MonitorWatchdogReceiver.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + WATCHDOG_INTERVAL_MS,
                    WATCHDOG_INTERVAL_MS, pi);
        } catch (Exception e) {
            Log.d(TAG, "看门狗设置失败: " + e);
        }
    }

    private void cancelWatchdog() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = PendingIntent.getBroadcast(this, WATCHDOG_REQUEST_CODE,
                    new Intent(this, MonitorWatchdogReceiver.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.cancel(pi);
        } catch (Exception ignored) {
        }
    }

    /** 看门狗探活入口：确保扫描定时器在跑。 */
    public void ensureScanAlive() {
        mainHandler.removeCallbacks(periodicScan);
        mainHandler.postDelayed(periodicScan, POLL_INTERVAL_MS);
        Log.d(TAG, "看门狗: 扫描定时器已重新挂载");
    }

    /** 由 MainActivity 调用，开启或关闭语音抢单。 */
    public void setVoiceGrabEnabled(boolean enabled) {
        getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE)
                .edit().putBoolean(MainActivity.KEY_VOICE_GRAB, enabled).apply();
        applyVoiceGrabState(enabled);
    }

    private void applyVoiceGrabState(boolean enabled) {
        if (!enabled) {
            if (voiceGrabController != null) voiceGrabController.stop();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Log.d(TAG, "缺少麦克风权限，语音抢单未启动");
            return;
        }
        if (voiceGrabController == null) {
            voiceGrabController = new VoiceGrabController(this, new VoiceGrabController.Listener() {
                @Override
                public void onGrabCommand() {
                    grabFirstOrder();
                }

                @Override
                public void onNavigateCommand() {
                    clickRunCenter();
                }

                @Override
                public void onBackCommand() {
                    goBack();
                }

                @Override
                public void onSetRouteDeliveryCommand() {
                    setDeliveryTargetFromCurrentScreen();
                }
            });
        }
        voiceGrabController.start();
    }

    /** 语音触发自动抢单：蜂鸟为「右滑抢单」，找到首张订单卡片并向右滑动。 */
    public void grabFirstOrder() {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        Log.d(TAG, "语音抢单触发");
        if (!prefs.getBoolean(MainActivity.KEY_STARTED, false)) {
            Log.d(TAG, "语音抢单拦截: 接单未开始");
            showGrabFeedback("接单未开始，无法抢单");
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastGrabClickAt < 2_000L) {
            Log.d(TAG, "语音抢单拦截: 冷却中");
            showGrabFeedback("抢单冷却中，请稍等");
            return;
        }
        lastGrabClickAt = now;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                Log.d(TAG, "语音抢单拦截: root为空");
                showGrabFeedback("未获取到当前屏幕，请切换到蜂鸟众包");
                return;
            }
            CharSequence pkg = root.getPackageName();
            if (pkg == null || !isTargetApp(pkg.toString())) {
                Log.d(TAG, "语音抢单拦截: 前台=" + pkg);
                showGrabFeedback("已听到「抢」，但请先打开蜂鸟众包待抢单页");
                return;
            }
            if (!hasGrabButtonNode(root)) {
                Log.d(TAG, "语音抢单跳过: 屏幕上没有可抢订单");
                showGrabFeedback("当前蜂鸟页面没有可抢订单");
                return;
            }
            if (!withinDistanceRulesForGrab(root)) {
                Log.d(TAG, "语音抢单跳过: 首单距离超出设置范围");
                return;
            }
            if (swipeRightToGrab(root)) {
                Log.d(TAG, "语音抢单: 已右滑抢单");
                showGrabFeedback("已触发右滑抢单");
            } else if (clickFirstGrab(root)) {
                Log.d(TAG, "语音抢单: 右滑失败，已改点按钮");
                showGrabFeedback("已点击抢单按钮");
            } else {
                Log.d(TAG, "语音抢单: 右滑和点击均失败");
                showGrabFeedback("抢单失败，请手动处理");
            }
        } catch (Exception e) {
            Log.d(TAG, "语音抢单失败: " + e);
            showGrabFeedback("抢单异常，请手动处理");
        }
    }

    /** 语音指令「导航/跑单」：点击蜂鸟列表页上的跑单中心按钮。 */
    public void clickRunCenter() {
        Log.d(TAG, "语音指令: 点击跑单中心");
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                Log.d(TAG, "语音指令拦截: root为空");
                showGrabFeedback("未获取到当前屏幕，请先打开蜂鸟众包");
                return;
            }
            CharSequence pkg = root.getPackageName();
            if (pkg == null || !isTargetApp(pkg.toString())) {
                Log.d(TAG, "语音指令拦截: 前台=" + pkg);
                showGrabFeedback("已听到「导航/跑单」，请先打开蜂鸟众包列表页");
                return;
            }
            AccessibilityNodeInfo node = findRunCenterNode(root);
            if (node == null) {
                // 按钮可能是纯图片节点：跑单中心固定在「刷新订单」左侧，按位置兜底点击
                if (clickLeftOfRefresh(root)) {
                    Log.d(TAG, "语音指令: 已点击刷新订单左侧的跑单中心");
                    showGrabFeedback("已点击跑单中心");
                    return;
                }
                Log.d(TAG, "语音指令跳过: 未找到跑单中心按钮");
                showGrabFeedback("当前页面没有跑单中心按钮");
                return;
            }
            if (clickNodeUpwards(node)) {
                Log.d(TAG, "语音指令: 已点击跑单中心");
                showGrabFeedback("已点击跑单中心");
            } else {
                Log.d(TAG, "语音指令: 点击跑单中心失败");
                showGrabFeedback("点击跑单中心失败，请手动操作");
            }
        } catch (Exception e) {
            Log.d(TAG, "语音指令失败: " + e);
            showGrabFeedback("跑单中心点击异常，请手动操作");
        }
    }

    /** 语音指令「返回/回去」：执行系统返回键回到上一页。 */
    public void goBack() {
        Log.d(TAG, "语音指令: 返回上一页");
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                showGrabFeedback("未获取到当前屏幕");
                return;
            }
            CharSequence pkg = root.getPackageName();
            if (pkg == null || !isTargetApp(pkg.toString())) {
                Log.d(TAG, "语音指令拦截: 返回时前台=" + pkg);
                showGrabFeedback("已听到「返回」，请先打开蜂鸟众包");
                return;
            }
            boolean ok = performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            Log.d(TAG, "语音指令: 返回操作 " + (ok ? "成功" : "失败"));
            showGrabFeedback(ok ? "已返回上一页" : "返回失败，请手动操作");
        } catch (Exception e) {
            Log.d(TAG, "语音指令返回失败: " + e);
            showGrabFeedback("返回异常，请手动操作");
        }
    }

    /** 按文本查找「跑单中心」按钮节点，优先完整词，再按「跑单」兜底。 */
    private AccessibilityNodeInfo findRunCenterNode(AccessibilityNodeInfo root) {
        String[] keywords = {"跑单中心", "跑单"};
        for (String keyword : keywords) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(keyword);
            if (nodes == null) continue;
            for (AccessibilityNodeInfo node : nodes) {
                if (node == null) continue;
                CharSequence t = node.getText();
                CharSequence d = node.getContentDescription();
                String s = t != null ? t.toString() : (d != null ? d.toString() : "");
                s = s.trim();
                if (s.contains("跑单中心") || s.equals("跑单")) return node;
            }
        }
        return null;
    }

    /** 从文字节点向上找最近的「可点击」节点并触发点击。 */
    private boolean clickNodeUpwards(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        for (int i = 0; current != null && i < 6; i++) {
            if (current.isClickable()) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            current = current.getParent();
        }
        return false;
    }

    /** 跑单中心是图片按钮时按位置兜底：它在底部大按钮（刷新订单/立即上线）的左侧、同一行。 */
    private boolean clickLeftOfRefresh(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo refresh = findBottomActionButton(root);
        if (refresh == null) {
            Log.d(TAG, "语音指令: 未找到刷新订单/立即上线按钮");
            return false;
        }
        Rect refreshRect = new Rect();
        refresh.getBoundsInScreen(refreshRect);
        if (refreshRect.width() <= 0 || refreshRect.height() <= 0) return false;

        // 1) 逐层向上，找刷新订单左侧、同一水平带、且最贴近刷新订单的可点击按钮
        AccessibilityNodeInfo current = refresh;
        for (int level = 0; current != null && level < 6; level++) {
            AccessibilityNodeInfo parent = current.getParent();
            if (parent == null) break;
            AccessibilityNodeInfo best = null;
            int bestRight = -1;
            for (int i = 0; i < parent.getChildCount(); i++) {
                AccessibilityNodeInfo child = parent.getChild(i);
                if (child == null || child == current) continue;
                Rect r = new Rect();
                child.getBoundsInScreen(r);
                if (r.width() <= 0 || r.height() <= 0) continue;
                if (r.right <= refreshRect.left + 2
                        && Math.abs(r.centerY() - refreshRect.centerY())
                        <= Math.max(refreshRect.height() * 2, 200)
                        && r.right > bestRight) {
                    bestRight = r.right;
                    best = child;
                }
            }
            if (best != null && clickNodeUpwards(best)) return true;
            current = parent;
        }

        // 2) 坐标兜底：找刷新订单的可点击容器，点其左侧约 15% 容器宽度的位置（底部导航按钮宽度）
        AccessibilityNodeInfo container = refresh;
        for (int i = 0; container != null && i < 6; i++) {
            if (container.isClickable()) break;
            container = container.getParent();
        }
        if (container != null) {
            Rect cr = new Rect();
            container.getBoundsInScreen(cr);
            if (cr.width() > 0 && cr.height() > 0) {
                int x = Math.max(10, cr.left - (int) (cr.width() * 0.15));
                int y = cr.centerY();
                Log.d(TAG, "语音指令: 按坐标点击跑单中心(" + x + "," + y + ")");
                return dispatchTap(x, y);
            }
        }
        return false;
    }

    /** 底部大按钮文字：上线时是「刷新订单」，下线时是「立即上线」。 */
    private AccessibilityNodeInfo findBottomActionButton(AccessibilityNodeInfo root) {
        for (String keyword : new String[]{"刷新订单", "立即上线"}) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(keyword);
            if (nodes != null && !nodes.isEmpty()) return nodes.get(0);
        }
        return null;
    }

    private boolean dispatchTap(int x, int y) {
        try {
            Path path = new Path();
            path.moveTo(x, y);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(path, 0, 80))
                    .build();
            return dispatchGesture(gesture, null, null);
        } catch (Exception e) {
            Log.d(TAG, "语音指令点击失败: " + e);
            return false;
        }
    }

    /**
     * 语音抢单前的距离校验：只允许抢取货/送货距离都符合设置的订单，
     * 防止喊「抢」时误抢超出距离范围的订单。
     */
    private boolean withinDistanceRulesForGrab(AccessibilityNodeInfo root) {
        StringBuilder text = new StringBuilder();
        List<Integer> tops = new ArrayList<>();
        collectTextOnly(root, 0, text, tops);
        String screenText = text.toString();
        if (screenText.isEmpty()) {
            Log.d(TAG, "语音抢单距离校验: 屏幕文字为空");
            showGrabFeedback("未读取到订单距离，已取消抢单");
            return false;
        }
        int[] card = OrderParser.parseFirstCard(screenText, tops);
        if (card == null) {
            Log.d(TAG, "语音抢单距离校验: 无法解析首单距离");
            showGrabFeedback("未解析到首单距离，已取消抢单");
            return false;
        }
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        int pickupLimit = prefs.getInt(MainActivity.KEY_PICKUP_THRESHOLD, MainActivity.DEFAULT_PICKUP_THRESHOLD);
        int deliveryLimit = prefs.getInt(MainActivity.KEY_DELIVERY_THRESHOLD, MainActivity.DEFAULT_DELIVERY_THRESHOLD);
        Log.d(TAG, "语音抢单距离校验: 首单取货" + card[0] + "米(上限" + pickupLimit + "米) 送货" + card[1] + "米(上限" + deliveryLimit + "米)");
        List<String> exceeded = new ArrayList<>();
        if (card[0] > pickupLimit) exceeded.add("取货" + card[0] + "米超上限" + pickupLimit + "米");
        if (card[1] > deliveryLimit) exceeded.add("送货" + card[1] + "米超上限" + deliveryLimit + "米");
        if (!exceeded.isEmpty()) {
            showGrabFeedback("首单" + join(exceeded, "、") + "，不抢");
            return false;
        }
        return true;
    }

    /** 只收集屏幕文字和字符坐标，不触碰轮询用的 tab/标记状态。 */
    private void collectTextOnly(AccessibilityNodeInfo node, int depth, StringBuilder out, List<Integer> tops) {
        if (node == null || depth > MAX_DEPTH || !node.isVisibleToUser()) return;
        CharSequence nodeText = node.getText();
        CharSequence nodeDesc = node.getContentDescription();
        if (nodeText != null && nodeText.length() > 0) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            for (int i = 0; i < nodeText.length() + 1; i++) tops.add(bounds.top);
            out.append(nodeText).append(" ");
        }
        if (nodeDesc != null && nodeDesc.length() > 0) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            for (int i = 0; i < nodeDesc.length() + 1; i++) tops.add(bounds.top);
            out.append(nodeDesc).append(" ");
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collectTextOnly(node.getChild(i), depth + 1, out, tops);
        }
    }

    /** 只收集带坐标的文本片段，用于详情页快捷设置顺路送货地址。 */
    private void collectSpansOnly(AccessibilityNodeInfo node, int depth,
                                  List<OrderParser.ScreenTextSpan> out) {
        if (node == null || depth > MAX_DEPTH || !node.isVisibleToUser()) return;
        CharSequence nodeText = node.getText();
        CharSequence nodeDesc = node.getContentDescription();
        Rect bounds = null;
        if (nodeText != null && nodeText.length() > 0) {
            String s = nodeText.toString().trim();
            if (!s.isEmpty()) {
                bounds = new Rect();
                node.getBoundsInScreen(bounds);
                out.add(new OrderParser.ScreenTextSpan(s, bounds.left, bounds.top, bounds.right, bounds.bottom));
            }
        }
        if (nodeDesc != null && nodeDesc.length() > 0) {
            String s = nodeDesc.toString().trim();
            if (!s.isEmpty()) {
                if (bounds == null) {
                    bounds = new Rect();
                    node.getBoundsInScreen(bounds);
                }
                out.add(new OrderParser.ScreenTextSpan(s, bounds.left, bounds.top, bounds.right, bounds.bottom));
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collectSpansOnly(node.getChild(i), depth + 1, out);
        }
    }

    /** 从当前蜂鸟订单详情页提取送货地址并设置为顺路目标（同时记录到 4 个历史槽位）。 */
    public void setDeliveryTargetFromCurrentScreen() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                FloatingStatus.showFeedback(this, "请先打开蜂鸟订单详情页", 0xCCB71C1C, 2600L);
                return;
            }
            CharSequence pkg = root.getPackageName();
            if (pkg == null || !isTargetApp(pkg.toString())) {
                FloatingStatus.showFeedback(this, "请先打开蜂鸟订单详情页", 0xCCB71C1C, 2600L);
                return;
            }
            List<OrderParser.ScreenTextSpan> spans = new ArrayList<>();
            collectSpansOnly(root, 0, spans);
            String deliveryAddr = OrderParser.parseDetailDeliveryAddress(spans);
            if (deliveryAddr == null) {
                String[] cardAddrs = OrderParser.parseFirstCardAddresses(spans);
                if (cardAddrs != null && cardAddrs[1] != null) {
                    deliveryAddr = OrderParser.stripLongNoteParentheticals(cardAddrs[1]);
                }
            }
            if (deliveryAddr == null || deliveryAddr.isEmpty()) {
                StringBuilder dump = new StringBuilder();
                int limit = Math.min(spans.size(), 20);
                for (int i = 0; i < limit; i++) {
                    OrderParser.ScreenTextSpan sp = spans.get(i);
                    dump.append("[").append(sp.left).append(",").append(sp.top).append("]")
                            .append(sp.text).append(" | ");
                }
                Log.d(TAG, "详情页未能提取送货地址，spans=" + dump);
                FloatingStatus.showFeedback(this, "未识别到送货地址，请确认在订单详情页", 0xCCB71C1C, 3000L);
                return;
            }
            final String resolvedTarget = deliveryAddr;
            FloatingStatus.showFeedback(this, "⏳ 正在解析：" + abbreviate(resolvedTarget, 10),
                    0xEEFB8C00, 0L);
            executor.execute(() -> {
                RouteGeocoder geocoder = new RouteGeocoder(this);
                RouteMatcher.GeoPoint point = geocoder.resolve(resolvedTarget);
                if (point == null) {
                    mainHandler.post(() -> {
                        FloatingStatus.showFeedback(this,
                                "地址解析失败：" + abbreviate(resolvedTarget, 12),
                                0xCCB71C1C, 3500L);
                        Toast.makeText(this, "地址解析失败：" + resolvedTarget, Toast.LENGTH_SHORT).show();
                    });
                    return;
                }
                SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
                SharedPreferences.Editor editor = prefs.edit()
                        .putString(RoutePreferenceActivity.KEY_ROUTE_DELIVERY_NAME, resolvedTarget)
                        .putFloat(RoutePreferenceActivity.KEY_ROUTE_DELIVERY_LAT, (float) point.lat)
                        .putFloat(RoutePreferenceActivity.KEY_ROUTE_DELIVERY_LNG, (float) point.lng);
                if (TextUtils.isEmpty(prefs.getString(RoutePreferenceActivity.KEY_ROUTE_PICKUP_NAME, ""))) {
                    editor.putBoolean(RoutePreferenceActivity.KEY_ROUTE_USE_CUSTOM_PICKUP, false);
                    RiderLocation.get(this).ensureStarted();
                }
                editor.apply();
                routePrefsDirty = true;
                mainHandler.post(() -> {
                    FloatingStatus.showFeedback(this,
                            "✅ 已设顺路送货：" + abbreviate(resolvedTarget, 12),
                            0xEE2E7D32, 3500L);
                    Toast.makeText(this, "已设为顺路送货目标：" + resolvedTarget, Toast.LENGTH_SHORT).show();
                });
            });
        } catch (Exception e) {
            Log.d(TAG, "详情页设置顺路目标失败: " + e);
            FloatingStatus.showFeedback(this, "设置顺路目标异常", 0xCCB71C1C, 2600L);
        }
    }

    private static String abbreviate(String s, int maxChars) {
        if (s == null || s.length() <= maxChars) return s == null ? "" : s;
        return s.substring(0, maxChars) + "…";
    }

    private static String join(List<String> parts, String separator) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(separator);
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private void showGrabFeedback(String message) {
        try {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Log.d(TAG, "抢单提示失败: " + e);
        }
        FloatingStatus.alert(this, message);
    }

    /** 找到第一个「抢单/接受转单」按钮所在的文字节点。 */
    private AccessibilityNodeInfo findGrabNode(AccessibilityNodeInfo root) {
        return findGrabButton(root);
    }

    /** 按关键词查找「抢单」或「接受转单」按钮节点。 */
    private AccessibilityNodeInfo findGrabButton(AccessibilityNodeInfo root) {
        String[] keywords = {"抢单", "接受转单", "抢"};
        for (String keyword : keywords) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(keyword);
            if (nodes == null) continue;
            for (AccessibilityNodeInfo node : nodes) {
                if (node == null) continue;
                CharSequence t = node.getText();
                if (t != null && isGrabButtonText(t.toString().trim())) return node;
            }
        }
        return null;
    }

    private boolean isGrabButtonText(String text) {
        return text.equals("抢单") || text.equals("抢") || text.equals("接受转单")
                || text.contains("抢单") || text.contains("接受转单");
    }

    /** 蜂鸟为「右滑抢单」：在首单卡片/按钮行上从左侧向右滑动。 */
    private boolean swipeRightToGrab(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo node = findGrabNode(root);
        if (node == null) return false;
        Rect rect = new Rect();
        node.getBoundsInScreen(rect);
        AccessibilityNodeInfo current = node;
        // 向上找到可点击的卡片/按钮行，扩大滑动区域
        for (int i = 0; current != null && i < 6; i++) {
            if (current.isClickable()) {
                current.getBoundsInScreen(rect);
                break;
            }
            current = current.getParent();
        }
        int width = rect.width();
        int height = rect.height();
        if (width <= 0 || height <= 0) return false;
        Random random = new Random();
        float startX = rect.left + width * 0.12f;
        float endX = rect.right - width * 0.08f;
        float y = rect.top + height * (0.30f + random.nextFloat() * 0.40f);
        long duration = 180L + random.nextInt(121);
        Path path = new Path();
        path.moveTo(startX, y);
        path.lineTo(endX, y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, duration))
                .build();
        boolean dispatched = dispatchGesture(gesture, null, null);
        Log.d(TAG, "语音右滑抢单: " + (dispatched ? "已发送" : "发送失败"));
        return dispatched;
    }

    private boolean hasGrabButtonNode(AccessibilityNodeInfo root) {
        return findGrabButton(root) != null;
    }

    private boolean clickFirstGrab(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo node = findGrabButton(root);
        AccessibilityNodeInfo current = node;
        for (int i = 0; current != null && i < 6; i++) {
            if (current.isClickable()) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            current = current.getParent();
        }
        return false;
    }

    private String detectSelectedTabFrom(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > MAX_DEPTH) return null;
        String label = matchTabLabel(node.getText());
        if (label == null) label = matchTabLabel(node.getContentDescription());
        if (label != null && isSelectedUpwards(node)) return label;
        for (int i = 0; i < node.getChildCount(); i++) {
            String found = detectSelectedTabFrom(node.getChild(i), depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    private boolean isSelectedUpwards(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        for (int i = 0; current != null && i < 8; i++) {
            if (current.isSelected()) return true;
            current = current.getParent();
        }
        return false;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int eventType = event.getEventType();
        if (eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
            userTouching = true;
            lastUserTouchAt = System.currentTimeMillis();
        } else if (eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_END) {
            userTouching = false;
            lastUserTouchAt = System.currentTimeMillis();
        } else if (eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            // 横滑切换 tab（ViewPager 滚动）时按 scrollX 判断当前页，不依赖点击事件。
            AccessibilityNodeInfo src = event.getSource();
            if (src != null && src.isScrollable()) {
                int sx = event.getScrollX();
                int w = getResources().getDisplayMetrics().widthPixels;
                if (w > 0 && sx > 0) {
                    int page = Math.round((float) sx / w);
                    if (page >= 0 && page <= 2) {
                        lastTabPosition = page;
                        Log.d(TAG, "滑动tab位置: " + page);
                    }
                }
            }
        } else if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            AccessibilityNodeInfo src = event.getSource();
            if (src != null) {
                Rect r = new Rect();
                src.getBoundsInScreen(r);
                int pos = tabPositionOf(r);
                if (pos >= 0) {
                    lastTabPosition = pos;
                    Log.d(TAG, "点击tab位置: " + pos);
                }
            }
        }
        CharSequence pkgName = event.getPackageName();
        if (pkgName == null) return;
        Log.d(TAG, "收到事件: " + pkgName);
        if (!isTargetApp(pkgName.toString())) return;
        mainHandler.removeCallbacks(pendingCheck);
        mainHandler.postDelayed(pendingCheck, DEBOUNCE_MS);
    }

    private void processScreen() {
        onActiveOrderList = false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            FloatingStatus.setDetailAction(this, false, null);
            pollLog("轮询: root为空");
            return;
        }
        CharSequence rootPkg = root.getPackageName();
        if (rootPkg == null) {
            FloatingStatus.setDetailAction(this, false, null);
            pollLog("轮询: 前台包名为空");
            return;
        }
        if (!isTargetApp(rootPkg.toString())) {
            FloatingStatus.setDetailAction(this, false, null, null);
            FloatingStatus.hideRouteBadge(this);
            pollLog("轮询跳过: 前台=" + rootPkg);
            return;
        }
        selectedTab = null;
        hasGrabButton = false;
        hasRefreshButton = false;
        hasTaskMarker = false;
        hasTimeWindow = false;
        hasDistanceKm = false;
        tabBarCandidates.clear();
        tabIndicatorCandidates.clear();
        textBuilder.setLength(0);
        charTops.clear();
        screenTextSpans.clear();
        collect(root, 0);
        resolveTabBar();
        boolean onDetail = (tabBarTop < 0 || tabBarBottom < 0)
                && OrderParser.isOrderDetailPage(textBuilder.toString());
        boolean grabPage = !onDetail && isGrabPage();
        if (onDetail) {
            String label = OrderParser.detailPageLabel(textBuilder.toString());
            FloatingStatus.setDetailAction(this, true, label, this::setDeliveryTargetFromCurrentScreen);
        } else if (grabPage) {
            boolean autoRefresh = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE)
                    .getBoolean(MainActivity.KEY_AUTO_REFRESH, MainActivity.DEFAULT_AUTO_REFRESH);
            FloatingStatus.setGrabRefreshToggle(this, true, autoRefresh, this::toggleAutoRefreshFromOverlay);
        } else {
            FloatingStatus.setDetailAction(this, false, null, null);
        }
        if (!grabPage) {
            FloatingStatus.hideRouteBadge(this);
            String reason = selectedTab == null ? "未识别到待抢单页" : "当前页签: " + selectedTab;
            if (hasTaskMarker) reason += " (任务页)";
            pollLog("跳过: " + reason);
            return;
        }
        String text = textBuilder.toString();
        if (text.isEmpty()) {
            pollLog("轮询: 蜂鸟屏幕文字为空");
            return;
        }
        Log.d(TAG, "屏幕文字(" + text.length() + "字): " + text.substring(0, Math.min(text.length(), 300)));
        List<Integer> tops = new ArrayList<>(charTops);
        List<OrderParser.ScreenTextSpan> spans = new ArrayList<>(screenTextSpans);
        updateScreenChange(text);
        onActiveOrderList = true;
        executor.execute(() -> handleText(text, tops, spans));
    }

    /** 判定当前是否为「待抢单」列表页。
     *  只有带底部 tab 栏的列表页才允许自动刷新；订单详情、地图/导航页没有 tab 栏，一律禁止刷新。
     *  待取货/待送达（tab 1/2）是已经抢到手的任务，无论页面内容如何都禁止刷新；
     *  待抢单（tab 0）才允许自动刷新。 */
    private boolean isGrabPage() {
        // 没有识别到底部 tab 栏 → 不是待抢单列表页（详情/地图/导航等），禁止刷新。
        if (tabBarTop < 0 || tabBarBottom < 0) return false;
        // 已确认在待取货/待送达 tab：无条件禁止刷新，不依赖页面内容判断，
        // 避免任务卡片里的「x分钟内送达 + km」被误当成待抢单列表。
        if (lastTabPosition == 1 || lastTabPosition == 2) return false;
        // 已确认在待抢单 tab：有抢单按钮、订单列表特征或空列表刷新按钮，都算待抢单页。
        if (lastTabPosition == 0) {
            if (hasGrabButton) return true;
            if (hasTimeWindow && hasDistanceKm) return true;
            if (hasRefreshButton) return true;
            return false;
        }
        // 位置未知（服务刚启动/还没点过 tab）：任务页特征词优先视为任务页，
        // 否则只用明确的抢单页特征保守判定，避免误刷任务页。
        if (hasTaskMarker) {
            lastTabPosition = 1;
            return false;
        }
        if (hasGrabButton) {
            lastTabPosition = 0;
            return true;
        }
        // 不靠「x分钟内送达+km」猜页面：待取货/待送达的任务卡片同样有这两样，
        // 位置未知时宁可先不刷新，等指示条/点击/滑动把 tab 位置确定下来。
        return false;
    }

    /** 从控件树里找底部 tab 栏的三等分节点，记住它的上下边界。 */
    private void resolveTabBar() {
        tabBarTop = -1;
        tabBarBottom = -1;
        if (tabBarCandidates.size() < 3) return;
        Rect best = null;
        int bestCount = 0;
        for (Rect a : tabBarCandidates) {
            Rect group = null;
            int count = 0;
            for (Rect b : tabBarCandidates) {
                if (Math.abs(a.top - b.top) <= 20) {
                    count++;
                    if (group == null) group = new Rect(a);
                    group.union(b);
                }
            }
            if (count > bestCount) {
                bestCount = count;
                best = group;
            }
        }
        if (best != null && bestCount >= 3) {
            tabBarTop = best.top;
            tabBarBottom = best.bottom;
            Log.d(TAG, "tab栏范围: top=" + tabBarTop + " bottom=" + tabBarBottom);
            // 用选中指示条确定当前 tab：指示条贴在 tab 栏底边，中心在左/中/右三等分。
            int w = getResources().getDisplayMetrics().widthPixels;
            for (Rect c : tabIndicatorCandidates) {
                if (c.bottom >= tabBarBottom - 8 && c.bottom <= tabBarBottom + 14
                        && c.centerX() >= 0 && c.centerX() <= w) {
                    int pos = c.centerX() < w / 3 ? 0
                            : c.centerX() < w * 2 / 3 ? 1 : 2;
                    if (pos != lastTabPosition) {
                        Log.d(TAG, "tab指示条位置: " + pos);
                    }
                    lastTabPosition = pos;
                    break;
                }
            }
        }
    }

    /** 根据点击位置判断点的是第几个 tab。 */
    private int tabPositionOf(Rect r) {
        if (tabBarTop < 0 || r == null) return -1;
        int cy = r.centerY();
        if (cy < tabBarTop - 10 || cy > tabBarBottom + 10) return -1;
        int cx = r.centerX();
        int w = getResources().getDisplayMetrics().widthPixels;
        if (w <= 0) return -1;
        if (cx < w / 3) return 0;
        if (cx < w * 2 / 3) return 1;
        return 2;
    }

    /** 在待抢单列表页顶部悬浮条一键切换自动刷新开关，无需切回闪单主界面。 */
    private void toggleAutoRefreshFromOverlay() {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        boolean next = !prefs.getBoolean(MainActivity.KEY_AUTO_REFRESH, MainActivity.DEFAULT_AUTO_REFRESH);
        prefs.edit().putBoolean(MainActivity.KEY_AUTO_REFRESH, next).apply();
        if (next) {
            nextRefreshAt = 0L;
        }
        FloatingStatus.setGrabRefreshToggle(this, true, next, this::toggleAutoRefreshFromOverlay);
        Toast.makeText(this, next ? "自动刷新已开启" : "自动刷新已关闭（可手动刷新）",
                Toast.LENGTH_SHORT).show();
    }

    private void updateScreenChange(String text) {
        String fingerprint = text.substring(0, Math.min(text.length(), 200));
        if (!fingerprint.equals(lastScreenFingerprint)) {
            lastScreenFingerprint = fingerprint;
            lastScreenChangedAt = System.currentTimeMillis();
        }
    }

    private void maybeAutoRefresh() {
        if (!onActiveOrderList) return;
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        if (!prefs.getBoolean(MainActivity.KEY_STARTED, false)) return;
        if (!prefs.getBoolean(MainActivity.KEY_AUTO_REFRESH, MainActivity.DEFAULT_AUTO_REFRESH)) return;
        long now = System.currentTimeMillis();
        if (userTouching) return;
        if (now - lastUserTouchAt < USER_TOUCH_COOLDOWN_MS) return;
        if (now - OrderEvaluator.get(this).getLastAlertAt() < AUTO_REFRESH_PAUSE_AFTER_ALERT_MS) return;
        if (now - lastScreenChangedAt < STABLE_BEFORE_REFRESH_MS) return;
        if (nextRefreshAt == 0L) nextRefreshAt = now + randomRefreshDelay();
        if (now < nextRefreshAt) return;
        nextRefreshAt = now + randomRefreshDelay();
        lastRefreshAt = now;
        performPullRefresh();
    }

    private long randomRefreshDelay() {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        int minSec = MainActivity.normalizeRefreshSeconds(
                prefs.getInt(MainActivity.KEY_REFRESH_MIN_SECONDS, MainActivity.DEFAULT_REFRESH_MIN_SECONDS));
        int maxSec = MainActivity.normalizeRefreshSeconds(
                prefs.getInt(MainActivity.KEY_REFRESH_MAX_SECONDS, MainActivity.DEFAULT_REFRESH_MAX_SECONDS));
        if (maxSec < minSec) maxSec = minSec;
        long spanMs = (maxSec - minSec) * 1000L;
        return minSec * 1000L + ThreadLocalRandom.current().nextLong(spanMs + 1);
    }

    /** 优先点击蜂鸟页面底部的「刷新订单」按钮；找不到按钮时再退回下拉刷新手势。 */
    private void performPullRefresh() {
        if (clickRefreshOrder()) return;
        try {
            DisplayMetrics metrics = getResources().getDisplayMetrics();
            int width = metrics.widthPixels;
            int height = metrics.heightPixels;
            Random random = new Random();
            // 每次随机落点、轨迹和时长，模拟真人下拉，降低风控识别。
            float startY = height * (0.20f + random.nextFloat() * 0.08f);
            float endY = height * (0.70f + random.nextFloat() * 0.10f);
            float centerX = width * (0.45f + random.nextFloat() * 0.10f);
            float midY = (startY + endY) / 2.0f;
            float driftX = width * (random.nextFloat() * 0.10f - 0.05f);
            long duration = 180L + random.nextInt(181);
            Path path = new Path();
            path.moveTo(centerX, startY);
            path.cubicTo(centerX + driftX, midY, centerX - driftX, midY, centerX, endY);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(path, 0, duration))
                    .build();
            boolean dispatched = dispatchGesture(gesture, null, null);
            Log.d(TAG, "自动下拉刷新: " + (dispatched ? "已发送" : "发送失败") + " 时长" + duration + "ms");
        } catch (Exception e) {
            Log.d(TAG, "自动下拉刷新失败: " + e);
        }
    }

    private boolean clickRefreshOrder() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText("刷新订单");
        boolean found = false;
        for (AccessibilityNodeInfo node : nodes) {
            if (node == null) continue;
            found = true;
            AccessibilityNodeInfo current = node;
            for (int i = 0; current != null && i < 6; i++) {
                if (current.isClickable()) {
                    boolean clicked = current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    Log.d(TAG, "点击刷新订单按钮: " + (clicked ? "成功" : "失败"));
                    return clicked;
                }
                current = current.getParent();
            }
        }
        if (found) {
            Log.d(TAG, "找到刷新订单节点，但未找到可点击父节点");
        }
        return false;
    }

    private void appendNodeText(CharSequence text, AccessibilityNodeInfo node) {
        if (text == null || text.length() == 0) return;
        noteContentMarkers(text);
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        for (int i = 0; i < text.length() + 1; i++) {
            charTops.add(bounds.top);
        }
        textBuilder.append(text).append(' ');
    }

    private void appendNodeSpan(CharSequence text, AccessibilityNodeInfo node) {
        if (text == null || text.length() == 0) return;
        String s = text.toString().trim();
        if (s.isEmpty()) return;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        screenTextSpans.add(new OrderParser.ScreenTextSpan(s, bounds.left, bounds.top, bounds.right, bounds.bottom));
    }

    /** 根据页面文字标记当前页面类型，避免依赖不可靠的 tab 选中状态。 */
    private void noteContentMarkers(CharSequence text) {
        String s = text.toString().trim();
        if (s.equals("抢单") || s.equals("抢") || s.equals("接受转单")
                || GRAB_MULTI_BUTTON.matcher(s).matches()) {
            hasGrabButton = true;
            return;
        }
        if (s.contains("刷新订单")) {
            hasRefreshButton = true;
            return;
        }
        if (s.contains("分钟内")) hasTimeWindow = true;
        if (s.contains("km") || DISTANCE_NODE.matcher(s).matches()) hasDistanceKm = true;
        for (String marker : TASK_MARKERS) {
            if (s.contains(marker)) {
                hasTaskMarker = true;
                return;
            }
        }
    }

    /** 识别底部tab栏当前选中的页签，只有「待抢单」页才参与解析。 */
    private void detectTab(AccessibilityNodeInfo node) {
        String label = matchTabLabel(node.getText());
        if (label == null) label = matchTabLabel(node.getContentDescription());
        if (label == null) return;
        AccessibilityNodeInfo current = node;
        for (int i = 0; current != null && i < 8; i++) {
            if (current.isSelected()) {
                selectedTab = label;
                return;
            }
            current = current.getParent();
        }
    }

    private String matchTabLabel(CharSequence text) {
        if (text == null) return null;
        String s = text.toString().trim();
        for (String tab : TAB_LABELS) {
            if (s.equals(tab) || s.startsWith(tab) || s.contains(tab)) return tab;
        }
        return null;
    }

    private void collect(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > MAX_DEPTH || !node.isVisibleToUser()) return;
        detectTab(node);
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        int w = getResources().getDisplayMetrics().widthPixels;
        int h = getResources().getDisplayMetrics().heightPixels;
        // 底部 tab 栏特征：可点击、高度 50~180、宽度不小于屏宽1/4、位于屏幕上段。
        if (node.isClickable() && r.height() >= 50 && r.height() <= 180
                && r.width() >= w / 4 && r.top >= 150 && r.top <= 450) {
            tabBarCandidates.add(new Rect(r));
        } else if (!node.isClickable() && r.height() >= 4 && r.height() <= 24
                && r.width() >= 40 && r.width() <= 500
                && r.top >= 150 && r.top <= 450) {
            // 选中 tab 的下划指示条：非可点击的小横条，随当前 tab 移动。
            tabIndicatorCandidates.add(new Rect(r));
        }
        // 只收集当前屏幕可见区域内的节点，避免 ViewPager 离屏缓存的待取货/待送达页面被误扫。
        boolean onScreen = r.right > 0 && r.left < w && r.bottom > 0 && r.top < h;
        if (onScreen && textBuilder.length() < MAX_TEXT_LENGTH) {
            CharSequence nodeText = node.getText();
            CharSequence nodeDesc = node.getContentDescription();
            appendNodeText(nodeText, node);
            appendNodeText(nodeDesc, node);
            appendNodeSpan(nodeText, node);
            appendNodeSpan(nodeDesc, node);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collect(node.getChild(i), depth + 1);
        }
    }

    /** 最多判定待抢单列表的前 N 个订单（含合单拆出的子单）。 */
    private static final int MAX_CARDS_TO_CHECK = 4;

    private void handleText(String text, List<Integer> tops, List<OrderParser.ScreenTextSpan> spans) {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        if (!prefs.getBoolean(MainActivity.KEY_STARTED, false)) return;
        int cardCount = OrderParser.cardCount(text, tops);
        if (cardCount == 0) {
            pollLog("未解析到距离");
            return;
        }
        OrderEvaluator evaluator = OrderEvaluator.get(this);
        if (baselineDirty) {
            baselineDirty = false;
            evaluator.clearAlertedHistory();
            Log.d(TAG, "阈值已修改，清空去重记录重新评估");
        }
        if (routePrefsDirty) {
            routePrefsDirty = false;
            evaluator.clearRouteRejectedHistory();
            Log.d(TAG, "顺路偏好已变更，清空顺路过滤记录重新评估");
        }
        if (!baselineReady) {
            baselineReady = true;
            Log.d(TAG, "首次扫描，建立基线（共" + cardCount + "张卡）");
            return;
        }
        int checkCount = Math.min(cardCount, MAX_CARDS_TO_CHECK);
        for (int i = 0; i < checkCount; i++) {
            evaluator.evaluateCard(text, tops, spans, i, prefs, null, this::pollLog);
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        instance = null;
        mainHandler.removeCallbacks(pendingCheck);
        mainHandler.removeCallbacks(periodicScan);
        cancelWatchdog();
        RiderLocation.get(this).stop();
        if (voiceGrabController != null) {
            voiceGrabController.stop();
            voiceGrabController = null;
        }
        FloatingStatus.hide(this);
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        executor.shutdown();
    }

    @Override
    public void onInterrupt() {
    }

    private boolean isTargetApp(String pkg) {
        if (pkg.contains("fengniao") || pkg.contains("ele")) return true;
        try {
            ApplicationInfo info = getPackageManager().getApplicationInfo(pkg, 0);
            return String.valueOf(getPackageManager().getApplicationLabel(info)).contains("蜂鸟");
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }
}
