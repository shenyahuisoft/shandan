package com.shaudan.app;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.ComponentName;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import com.google.android.material.slider.RangeSlider;

import java.util.Collections;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    public static final String PREFS = "shaudan_prefs";
    public static final String KEY_STARTED = "started";
    public static final String KEY_PICKUP_THRESHOLD = "pickup_threshold_meters";
    public static final String KEY_DELIVERY_THRESHOLD = "delivery_threshold_meters";
    public static final String KEY_HIGH_PRICE_THRESHOLD_FEN = "high_price_threshold_fen";
    public static final String KEY_AUTO_REFRESH = "auto_refresh";
    public static final int DEFAULT_PICKUP_THRESHOLD = 1000;
    public static final int DEFAULT_DELIVERY_THRESHOLD = 5000;
    public static final int DEFAULT_HIGH_PRICE_FEN = 1000;
    public static final boolean DEFAULT_AUTO_REFRESH = true;
    public static final String KEY_REFRESH_MIN_SECONDS = "refresh_interval_min_seconds";
    public static final String KEY_REFRESH_MAX_SECONDS = "refresh_interval_max_seconds";
    public static final int DEFAULT_REFRESH_MIN_SECONDS = 5;
    public static final int DEFAULT_REFRESH_MAX_SECONDS = 15;
    /** 刷新间隔允许的边界（秒），超出按边界收敛。 */
    public static final int REFRESH_INTERVAL_MIN_LIMIT = 3;
    public static final int REFRESH_INTERVAL_MAX_LIMIT = 15;
    public static final String KEY_ALERT_VOLUME_PERCENT = "alert_volume_percent";
    public static final int DEFAULT_ALERT_VOLUME_PERCENT = 100;
    public static final String KEY_VOICE_GRAB = "voice_grab";
    public static final boolean DEFAULT_VOICE_GRAB = false;
    public static final int ALERT_NOTIFICATION_ID = 1001;
    private static final int REQ_RECORD_AUDIO = 2;
    public static final String KEY_ALERT_MESSAGE = "alert_message";
    public static final String KEY_ALERT_TITLE = "alert_title";
    public static final String KEY_ALERT_TIME = "alert_time";
    /** 调试开关：开启后所有首单都按顺路单处理，便于在没有真实顺路单时验证链路。 */
    public static final String KEY_DEBUG_FORCE_ROUTE = "debug_force_route";
    private static final long ALERT_VISIBLE_MS = 60_000;

    private SharedPreferences prefs;
    private TextView statusText;
    private Spinner pickupInput;
    private Spinner deliveryInput;
    private EditText highPriceInput;
    private RangeSlider refreshSlider;
    private TextView refreshValueText;
    private CheckBox autoRefreshCheck;
    private CheckBox voiceGrabCheck;
    private SeekBar volumeSlider;
    private TextView volumeText;
    private Button toggleButton;
    private Button routePrefButton;
    private Button a11yButton;
    private TextView alertText;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable pollAlert = new Runnable() {
        @Override
        public void run() {
            showLastAlert();
            uiHandler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        statusText = findViewById(R.id.status_text);
        pickupInput = findViewById(R.id.pickup_input);
        deliveryInput = findViewById(R.id.delivery_input);
        int halfScreen = Math.round(getResources().getDisplayMetrics().heightPixels * 0.5f);
        ((BoundedHeightSpinner) pickupInput).setMaxDropDownHeightPx(halfScreen);
        ((BoundedHeightSpinner) deliveryInput).setMaxDropDownHeightPx(halfScreen);
        highPriceInput = findViewById(R.id.high_price_input);
        refreshSlider = findViewById(R.id.refresh_slider);
        refreshValueText = findViewById(R.id.refresh_value_text);
        autoRefreshCheck = findViewById(R.id.auto_refresh_check);
        voiceGrabCheck = findViewById(R.id.voice_grab_check);
        volumeSlider = findViewById(R.id.volume_slider);
        volumeText = findViewById(R.id.volume_text);
        toggleButton = findViewById(R.id.btn_toggle);
        routePrefButton = findViewById(R.id.btn_route_pref);
        a11yButton = findViewById(R.id.btn_a11y);
        alertText = findViewById(R.id.alert_text);

        pickupInput.setSelection(indexForPickupMeters(prefs.getInt(KEY_PICKUP_THRESHOLD, DEFAULT_PICKUP_THRESHOLD)));
        deliveryInput.setSelection(indexForDeliveryMeters(prefs.getInt(KEY_DELIVERY_THRESHOLD, DEFAULT_DELIVERY_THRESHOLD)));
        highPriceInput.setText(formatYuan(prefs.getInt(KEY_HIGH_PRICE_THRESHOLD_FEN, DEFAULT_HIGH_PRICE_FEN)));
        int initMin = normalizeRefreshSeconds(
                prefs.getInt(KEY_REFRESH_MIN_SECONDS, DEFAULT_REFRESH_MIN_SECONDS));
        int initMax = Math.max(initMin, normalizeRefreshSeconds(
                prefs.getInt(KEY_REFRESH_MAX_SECONDS, DEFAULT_REFRESH_MAX_SECONDS)));
        refreshSlider.setValues((float) initMin, (float) initMax);
        updateRefreshText();
        refreshSlider.addOnChangeListener((slider, value, fromUser) -> updateRefreshText());
        autoRefreshCheck.setChecked(prefs.getBoolean(KEY_AUTO_REFRESH, DEFAULT_AUTO_REFRESH));
        autoRefreshCheck.setOnCheckedChangeListener((button, checked) ->
                prefs.edit().putBoolean(KEY_AUTO_REFRESH, checked).apply());
        voiceGrabCheck.setChecked(prefs.getBoolean(KEY_VOICE_GRAB, DEFAULT_VOICE_GRAB));
        voiceGrabCheck.setOnCheckedChangeListener((button, checked) ->
                onVoiceGrabChanged(checked));
        volumeSlider.setMax(100);
        volumeSlider.setProgress(prefs.getInt(KEY_ALERT_VOLUME_PERCENT, DEFAULT_ALERT_VOLUME_PERCENT));
        volumeText.setText(volumeSlider.getProgress() + "%");
        volumeSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                volumeText.setText(value + "%");
                prefs.edit().putInt(KEY_ALERT_VOLUME_PERCENT, value).apply();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        toggleButton.setOnClickListener(v -> onToggle());
        findViewById(R.id.btn_a11y).setOnClickListener(v ->
                onA11yClick());
        findViewById(R.id.btn_keepalive).setOnClickListener(v -> openKeepAliveSettings());
        findViewById(R.id.btn_poi).setOnClickListener(v ->
                startActivity(new Intent(this, PoiManageActivity.class)));
        findViewById(R.id.btn_route_test).setOnClickListener(v ->
                startActivity(new Intent(this, RouteTestActivity.class)));
        routePrefButton.setOnClickListener(v ->
                startActivity(new Intent(this, RoutePreferenceActivity.class)));
        View testButton = findViewById(R.id.btn_test);
        testButton.setOnClickListener(v -> AlertSender.send(this, 143, 7400));
        // 调试入口：长按"测试提醒"直接模拟一条顺路单，便于验证通知/文案/语音播报。
        testButton.setOnLongClickListener(v -> {
            AlertSender.sendRoute(this, 624, 3900, 0, -1, "调试用：取货差97m，送货差1.7km，夹角35.2度");
            Toast.makeText(this, "已模拟顺路单（语音播报：顺路单）", Toast.LENGTH_SHORT).show();
            return true;
        });
        // 强制顺路调试开关：开启后任意首单都走顺路提醒完整链路（抓取→解析→比对→提醒→语音）。
        CheckBox forceRouteCheck = findViewById(R.id.debug_force_route_check);
        forceRouteCheck.setChecked(prefs.getBoolean(KEY_DEBUG_FORCE_ROUTE, false));
        forceRouteCheck.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.edit().putBoolean(KEY_DEBUG_FORCE_ROUTE, isChecked).apply();
            Toast.makeText(this, isChecked ? "强制顺路：开（所有首单都按顺路单提醒）" : "强制顺路：关",
                    Toast.LENGTH_SHORT).show();
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_RECORD_AUDIO) return;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        voiceGrabCheck.setChecked(granted);
        if (!granted) {
            statusText.setText("未授予麦克风权限，语音抢单无法开启");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUi();
        uiHandler.post(pollAlert);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(pollAlert);
    }

    private void onToggle() {
        saveThresholds();
        boolean started = prefs.getBoolean(KEY_STARTED, false);
        if (!started && !hasA11yPermission()) {
            statusText.setText("请先开启屏幕读取权限（无障碍）");
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        if (!started && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        if (!started) {
            requestBatteryExemption();
        }
        prefs.edit().putBoolean(KEY_STARTED, !started).apply();
        refreshUi();
    }

    private boolean requestBatteryExemption() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void onVoiceGrabChanged(boolean checked) {
        if (checked && !hasRecordAudioPermission()) {
            voiceGrabCheck.setChecked(false);
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            return;
        }
        if (checked && !hasA11yPermission()) {
            voiceGrabCheck.setChecked(false);
            statusText.setText("语音抢单需要先开启屏幕读取权限");
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        if (checked && !prefs.getBoolean(KEY_STARTED, false)) {
            voiceGrabCheck.setChecked(false);
            statusText.setText("语音抢单需要先点击「开始接单」");
            Toast.makeText(this, "请先开始接单，再开启语音抢单", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.edit().putBoolean(KEY_VOICE_GRAB, checked).apply();
        if (OrderMonitorService.instance != null) {
            OrderMonitorService.instance.setVoiceGrabEnabled(checked);
        }
        if (checked) {
            Toast.makeText(this, "语音抢单已开启，说“抢”即可自动抢单", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean hasRecordAudioPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 小米保活引导：电池优化豁免 → 悬浮窗权限 → MIUI 自启动 → 应用详情页。 */
    private void openKeepAliveSettings() {
        if (requestBatteryExemption()) return;
        if (!Settings.canDrawOverlays(this)) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            Intent autostart = new Intent();
            autostart.setComponent(new ComponentName("com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"));
            startActivity(autostart);
            return;
        } catch (Exception ignored) {
        }
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception ignored) {
        }
    }

    private void onA11yClick() {
        if (hasA11yPermission() && OrderMonitorService.instance != null) {
            OrderMonitorService.instance.disableSelf();
            a11yButton.setText("开启屏幕读取权限");
        } else {
            if (hasA11yPermission() && OrderMonitorService.instance == null) {
                Toast.makeText(this, "请在无障碍设置中将「闪单」关闭后重新开启", Toast.LENGTH_LONG).show();
            }
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        }
    }

    private void showLastAlert() {
        long alertTime = prefs.getLong(KEY_ALERT_TIME, 0);
        if (System.currentTimeMillis() - alertTime > ALERT_VISIBLE_MS) {
            alertText.setText("");
            return;
        }
        String message = prefs.getString(KEY_ALERT_MESSAGE, "");
        String title = prefs.getString(KEY_ALERT_TITLE, "🔔 有新订单！");
        alertText.setText(title + message);
    }

    private void refreshUi() {
        boolean started = prefs.getBoolean(KEY_STARTED, false);
        toggleButton.setText(started ? "结束接单" : "开始接单");
        toggleButton.setBackgroundTintList(ColorStateList.valueOf(
                started ? 0xFFE53935 : 0xFF43A047));
        String routePickup = prefs.getString(RoutePreferenceActivity.KEY_ROUTE_PICKUP_NAME, "");
        String routeDelivery = prefs.getString(RoutePreferenceActivity.KEY_ROUTE_DELIVERY_NAME, "");
        boolean useCustomPickup = prefs.getBoolean(RoutePreferenceActivity.KEY_ROUTE_USE_CUSTOM_PICKUP, false);
        if (!TextUtils.isEmpty(routeDelivery)) {
            boolean dynamicPickup = !useCustomPickup || TextUtils.isEmpty(routePickup);
            routePrefButton.setText((dynamicPickup ? "🚗 回程顺路 → " : "🚗 顺路偏好 → ") + routeDelivery);
            routePrefButton.setBackgroundTintList(ColorStateList.valueOf(0xFF1976D2));
        } else {
            routePrefButton.setText("🚗 顺路偏好设置（未开启）");
            routePrefButton.setBackgroundTintList(ColorStateList.valueOf(0xFFFB8C00));
        }
        pickupInput.setEnabled(!started);
        deliveryInput.setEnabled(!started);
        highPriceInput.setEnabled(!started);
        refreshSlider.setEnabled(!started);
        autoRefreshCheck.setChecked(prefs.getBoolean(KEY_AUTO_REFRESH, DEFAULT_AUTO_REFRESH));
        autoRefreshCheck.setEnabled(!started);
        voiceGrabCheck.setEnabled(started);
        // 提醒音量运行中也可以随时调，不随开始/结束禁用。
        if (!hasA11yPermission()) {
            statusText.setText(started
                    ? "请开启屏幕读取权限后再开始接单"
                    : "屏幕读取已自动关闭；开始接单时需重新开启");
            a11yButton.setText("开启屏幕读取权限");
        } else if (OrderMonitorService.instance == null) {
            statusText.setText("无障碍开关已开但服务未连接，请点下方按钮关开一次");
            a11yButton.setText("重连屏幕读取服务（未连接）");
        } else if (started) {
            statusText.setText("接单提醒已开启：打开蜂鸟众包抢单列表即可");
            a11yButton.setText("临时关闭屏幕读取");
        } else {
            statusText.setText("接单提醒已关闭");
            a11yButton.setText("临时关闭屏幕读取");
        }
    }

    private boolean hasA11yPermission() {
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return enabled != null && enabled.contains(getPackageName())
                && enabled.contains(OrderMonitorService.class.getSimpleName());
    }

    private void saveThresholds() {
        OrderMonitorService.baselineDirty = true;
        prefs.edit()
                .putInt(KEY_PICKUP_THRESHOLD, selectedMeters(pickupInput, DEFAULT_PICKUP_THRESHOLD))
                .putInt(KEY_DELIVERY_THRESHOLD, selectedMeters(deliveryInput, DEFAULT_DELIVERY_THRESHOLD))
                .putInt(KEY_HIGH_PRICE_THRESHOLD_FEN, parseYuanToFen(highPriceInput, DEFAULT_HIGH_PRICE_FEN))
                .putInt(KEY_REFRESH_MIN_SECONDS, refreshMinValue())
                .putInt(KEY_REFRESH_MAX_SECONDS, refreshMaxValue())
                .apply();
    }

    private int refreshMinValue() {
        return normalizeRefreshSeconds(Math.round(Collections.min(refreshSlider.getValues())));
    }

    private int refreshMaxValue() {
        return normalizeRefreshSeconds(Math.round(Collections.max(refreshSlider.getValues())));
    }

    private void updateRefreshText() {
        int min = refreshMinValue();
        int max = refreshMaxValue();
        refreshValueText.setText(min == max ? min + " 秒" : min + " ~ " + max + " 秒");
    }

    public static int normalizeRefreshSeconds(int seconds) {
        return clampIndex(seconds, REFRESH_INTERVAL_MIN_LIMIT, REFRESH_INTERVAL_MAX_LIMIT);
    }

    private static int parseYuanToFen(EditText input, int fallbackFen) {
        String text = input.getText().toString().trim();
        if (TextUtils.isEmpty(text)) return fallbackFen;
        try {
            return (int) Math.round(Double.parseDouble(text) * 100);
        } catch (NumberFormatException e) {
            return fallbackFen;
        }
    }

    private static String formatYuan(int fen) {
        if (fen % 100 == 0) {
            return String.valueOf(fen / 100);
        }
        return String.format(Locale.CHINA, "%.2f", fen / 100.0);
    }

    private static int selectedMeters(Spinner spinner, int fallback) {
        return selectedSeconds(spinner, fallback);
    }

    private static int selectedSeconds(Spinner spinner, int fallback) {
        Object item = spinner.getSelectedItem();
        if (item == null) return fallback;
        String text = item.toString().trim();
        if (TextUtils.isEmpty(text)) return fallback;
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int indexForPickupMeters(int meters) {
        return clampIndex(Math.round((meters - 500) / 500f), 6);
    }

    private static int indexForDeliveryMeters(int meters) {
        return clampIndex(Math.round((meters - 1000) / 500f), 19);
    }

    private static int indexForRefreshSeconds(int seconds) {
        return clampIndex(Math.round((seconds - 5) / 5f), 5);
    }

    private static int clampIndex(int index, int count) {
        if (index < 0) return 0;
        if (index >= count) return count - 1;
        return index;
    }

    private static int clampIndex(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
