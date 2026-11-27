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
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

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
    private static final long MIN_ALERT_INTERVAL_MS = 3_000;
    private static final int MAX_TEXT_LENGTH = 8000;
    private static final int MAX_DEPTH = 30;
    private static final long POLL_INTERVAL_MS = 1_500;
    /** 自动刷新间隔随机 4~20 秒，避免固定频率触发风控。 */
    private static final long MIN_REFRESH_INTERVAL_MS = 4_000;
    private static final long REFRESH_INTERVAL_RANDOM_MS = 16_000;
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
    /** 地址达到这个楼层及以上时，在提醒中特别标注步梯高楼层。 */
    private static final int STAIR_FLOOR_ALERT = 6;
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

    private volatile long lastAlertAt;
    private volatile long lastRefreshAt;
    private volatile long nextRefreshAt;
    private volatile long lastScreenChangedAt;
    private volatile long lastUserTouchAt;
    private volatile long lastGrabClickAt;
    private volatile boolean userTouching;
    private volatile boolean onActiveOrderList;
    private String lastTopSignature;
    private String lastScreenFingerprint;
    private boolean baselineReady;
    public static volatile boolean baselineDirty;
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
            voiceGrabController = new VoiceGrabController(this, this::grabFirstOrder);
        }
        voiceGrabController.start();
    }

    /** 语音触发自动抢单：蜂鸟为「右滑抢单」，找到首张订单卡片并向右滑动。 */
    public void grabFirstOrder() {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        if (!prefs.getBoolean(MainActivity.KEY_STARTED, false)) return;
        long now = System.currentTimeMillis();
        if (now - lastGrabClickAt < 2_000L) return;
        lastGrabClickAt = now;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            CharSequence pkg = root.getPackageName();
            if (pkg == null || !isTargetApp(pkg.toString())) return;
            if (!hasGrabButtonNode(root)) {
                Log.d(TAG, "语音抢单跳过: 屏幕上没有可抢订单");
                return;
            }
            if (swipeRightToGrab(root)) {
                Log.d(TAG, "语音抢单: 已右滑抢单");
            } else if (clickFirstGrab(root)) {
                Log.d(TAG, "语音抢单: 右滑失败，已改点按钮");
            } else {
                Log.d(TAG, "语音抢单: 右滑和点击均失败");
            }
        } catch (Exception e) {
            Log.d(TAG, "语音抢单失败: " + e);
        }
    }

    /** 找到第一个「抢单/接受转单」按钮所在的文字节点。 */
    private AccessibilityNodeInfo findGrabNode(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText("抢单");
        if (nodes == null || nodes.isEmpty()) {
            nodes = root.findAccessibilityNodeInfosByText("接受转单");
        }
        if (nodes == null) return null;
        for (AccessibilityNodeInfo node : nodes) {
            if (node == null) continue;
            CharSequence t = node.getText();
            if (t != null) {
                String s = t.toString().trim();
                if (s.equals("抢单") || s.equals("接受转单") || s.equals("抢")) return node;
            }
        }
        return null;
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
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText("抢单");
        if (nodes == null || nodes.isEmpty()) {
            nodes = root.findAccessibilityNodeInfosByText("抢");
        }
        if (nodes == null) return false;
        for (AccessibilityNodeInfo node : nodes) {
            if (node == null) continue;
            CharSequence t = node.getText();
            if (t != null) {
                String s = t.toString().trim();
                if (s.equals("抢单") || s.equals("抢") || s.equals("接受转单")) return true;
            }
        }
        return false;
    }

    private boolean clickFirstGrab(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText("抢单");
        if (nodes == null || nodes.isEmpty()) {
            nodes = root.findAccessibilityNodeInfosByText("抢");
        }
        for (AccessibilityNodeInfo node : nodes) {
            if (node == null) continue;
            AccessibilityNodeInfo current = node;
            for (int i = 0; current != null && i < 6; i++) {
                if (current.isClickable()) {
                    return current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
                current = current.getParent();
            }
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
            pollLog("轮询: root为空");
            return;
        }
        CharSequence rootPkg = root.getPackageName();
        if (rootPkg == null) {
            pollLog("轮询: 前台包名为空");
            return;
        }
        if (!isTargetApp(rootPkg.toString())) {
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
        collect(root, 0);
        resolveTabBar();
        if (!isGrabPage()) {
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
        updateScreenChange(text);
        onActiveOrderList = true;
        executor.execute(() -> handleText(text, tops));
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
        if (now - lastAlertAt < AUTO_REFRESH_PAUSE_AFTER_ALERT_MS) return;
        if (now - lastScreenChangedAt < STABLE_BEFORE_REFRESH_MS) return;
        if (nextRefreshAt == 0L) nextRefreshAt = now + randomRefreshDelay();
        if (now < nextRefreshAt) return;
        nextRefreshAt = now + randomRefreshDelay();
        lastRefreshAt = now;
        performPullRefresh();
    }

    /** 每次刷新间隔随机 4~20 秒。 */
    private long randomRefreshDelay() {
        return MIN_REFRESH_INTERVAL_MS + ThreadLocalRandom.current().nextLong(REFRESH_INTERVAL_RANDOM_MS + 1);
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

    /** 根据页面文字标记当前页面类型，避免依赖不可靠的 tab 选中状态。 */
    private void noteContentMarkers(CharSequence text) {
        String s = text.toString().trim();
        if (s.equals("抢单") || s.equals("抢") || s.equals("接受转单")) {
            hasGrabButton = true;
            return;
        }
        if (s.contains("刷新订单")) {
            hasRefreshButton = true;
            return;
        }
        if (s.contains("分钟内")) hasTimeWindow = true;
        if (s.contains("km")) hasDistanceKm = true;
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
        if (node == null || depth > MAX_DEPTH) return;
        detectTab(node);
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        int w = getResources().getDisplayMetrics().widthPixels;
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
        CharSequence nodeText = node.getText();
        CharSequence nodeDesc = node.getContentDescription();
        // 即使文本已超长，也要继续识别tab，避免任务页因文字过长丢失底部栏信息。
        if (textBuilder.length() < MAX_TEXT_LENGTH) {
            appendNodeText(nodeText, node);
            appendNodeText(nodeDesc, node);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collect(node.getChild(i), depth + 1);
        }
    }

    private void handleText(String text, List<Integer> tops) {
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        if (!prefs.getBoolean(MainActivity.KEY_STARTED, false)) return;
        int[] card = OrderParser.parseFirstCard(text, tops);
        int floor = OrderParser.parseFloor(text, tops);
        Log.d(TAG, "楼层解析结果: " + floor);
        if (card == null) {
            pollLog("未解析到距离");
            return;
        }
        int priceCents = OrderParser.parsePrice(text, tops);
        pollLog("首单: 取货" + card[0] + "米 送货" + card[1] + "米 价格" + priceCents + "分");
        int pickupLimit = prefs.getInt(MainActivity.KEY_PICKUP_THRESHOLD, MainActivity.DEFAULT_PICKUP_THRESHOLD);
        int deliveryLimit = prefs.getInt(MainActivity.KEY_DELIVERY_THRESHOLD, MainActivity.DEFAULT_DELIVERY_THRESHOLD);
        int highPriceFen = prefs.getInt(MainActivity.KEY_HIGH_PRICE_THRESHOLD_FEN, MainActivity.DEFAULT_HIGH_PRICE_FEN);
        if (baselineDirty) {
            baselineDirty = false;
            lastTopSignature = null;
            Log.d(TAG, "阈值已修改，重新评估首单");
        }
        if (!baselineReady) {
            lastTopSignature = signatureOf(card, priceCents);
            baselineReady = true;
            Log.d(TAG, "首次扫描，建立基线");
            return;
        }
        String signature = signatureOf(card, priceCents);
        if (signature.equals(lastTopSignature)) return;
        boolean withinDelivery = card[1] <= deliveryLimit;
        if (!withinDelivery) return;
        boolean withinPickup = card[0] <= pickupLimit;
        boolean highPrice = priceCents >= 0 && priceCents >= highPriceFen;
        if (!withinPickup && !highPrice) return;
        lastTopSignature = signature;
        long now = System.currentTimeMillis();
        if (now - lastAlertAt < MIN_ALERT_INTERVAL_MS) return;
        lastAlertAt = now;
        boolean highFloor = floor >= STAIR_FLOOR_ALERT;
        if (highPrice) {
            Log.d(TAG, "新订单且为高价单，重点提醒: 取货" + card[0] + "米 送货" + card[1] + "米 价格"
                    + priceCents + "分" + (highFloor ? " 高楼层" + floor + "楼" : ""));
            AlertSender.sendHighPrice(this, card[0], card[1], priceCents, highFloor ? floor : 0);
        } else {
            Log.d(TAG, "新订单且符合条件，触发提醒: 取货" + card[0] + "米 送货" + card[1] + "米"
                    + (highFloor ? " 高楼层" + floor + "楼" : ""));
            AlertSender.send(this, card[0], card[1], highFloor ? floor : 0);
        }
    }

    private static String signatureOf(int[] card, int priceCents) {
        return card[0] + "-" + card[1] + "-" + priceCents;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        instance = null;
        mainHandler.removeCallbacks(pendingCheck);
        mainHandler.removeCallbacks(periodicScan);
        cancelWatchdog();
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
