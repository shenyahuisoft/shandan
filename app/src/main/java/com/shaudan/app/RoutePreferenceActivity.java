package com.shaudan.app;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.CheckBox;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.amap.api.maps.MapsInitializer;
import com.google.android.material.button.MaterialButton;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 顺路偏好设置页：设置希望取货/希望送货地址（从已标记地点选择，支持模糊搜索和手动输入）
 * 以及取货/送货/夹角判定条件。保存后，蜂鸟众包抓到的每个订单取货/送货地址都会和
 * 这两点对比，符合顺路条件才提醒。
 */
public class RoutePreferenceActivity extends AppCompatActivity {

    public static final String KEY_ROUTE_PICKUP_NAME = "route_pref_pickup_name";
    public static final String KEY_ROUTE_PICKUP_LAT = "route_pref_pickup_lat";
    public static final String KEY_ROUTE_PICKUP_LNG = "route_pref_pickup_lng";
    public static final String KEY_ROUTE_DELIVERY_NAME = "route_pref_delivery_name";
    public static final String KEY_ROUTE_DELIVERY_LAT = "route_pref_delivery_lat";
    public static final String KEY_ROUTE_DELIVERY_LNG = "route_pref_delivery_lng";
    /** 是否启用自定义希望取货地址（默认关闭，使用骑手当前实时位置）。 */
    public static final String KEY_ROUTE_USE_CUSTOM_PICKUP = "route_pref_use_custom_pickup";
    public static final String KEY_ROUTE_DELIVERY_HISTORY = "route_pref_delivery_history";
    private static final int MAX_DELIVERY_HISTORY = 4;
    private static final int REQ_LOCATION_PERMISSION = 1003;

    private static final int REQ_PICKUP_MAP = 1001;
    private static final int REQ_DELIVERY_MAP = 1002;

    public static final String KEY_CORRIDOR_WIDTH = "route_corridor_width_meters";
    public static final int DEFAULT_CORRIDOR_WIDTH = 1000;
    private static final int[] PICKUP_LIMITS = {500, 1000, 1500, 2000};
    private static final int[] DELIVERY_LIMITS = {1000, 2000, 3000, 4000, 5000, 6000, 7000, 8000, 9000, 10000};
    private static final int[] CORRIDOR_WIDTHS = {500, 1000, 1500, 2000, 3000};

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs;
    private AutoCompleteTextView pickupInput;
    private AutoCompleteTextView deliveryInput;
    private Spinner pickupLimitSpinner;
    private Spinner deliveryLimitSpinner;
    private Spinner angleLimitSpinner;
    private TextView statusText;
    private TextView currentLocationText;
    private TextView saveButton;
    private TextView clearButton;
    /** 地图选点返回的坐标；输入框文字被改掉后自动失效。 */
    private RouteMatcher.GeoPoint pendingPickup;
    private RouteMatcher.GeoPoint pendingDelivery;
    private String pickedPickupName;
    private String pickedDeliveryName;
    private final MaterialButton[] deliveryHistoryButtons = new MaterialButton[MAX_DELIVERY_HISTORY];
    private final List<HistoryPoi> deliveryHistory = new ArrayList<>();

    private static final class HistoryPoi {
        String name;
        double lat;
        double lng;
        long lastUsedAt;

        HistoryPoi(String name, double lat, double lng, long lastUsedAt) {
            this.name = name;
            this.lat = lat;
            this.lng = lng;
            this.lastUsedAt = lastUsedAt;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        MapsInitializer.updatePrivacyShow(this, true, true);
        MapsInitializer.updatePrivacyAgree(this, true);
        setContentView(R.layout.activity_route_preference);

        prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        List<Poi> allPois = PoiDb.get(this).allPois();
        Collections.sort(allPois, (a, b) -> {
            int cmp = Collator.getInstance(Locale.CHINA).compare(a.name, b.name);
            return cmp != 0 ? cmp : Long.compare(a.id, b.id);
        });
        int dropDownHeight = Math.round(getResources().getDisplayMetrics().heightPixels * 0.5f);

        pickupInput = findViewById(R.id.pref_pickup_input);
        deliveryInput = findViewById(R.id.pref_delivery_input);
        bind(pickupInput, new PoiFilterAdapter(this, new ArrayList<>(allPois)));
        bind(deliveryInput, new PoiFilterAdapter(this, new ArrayList<>(allPois)));
        pickupInput.setDropDownHeight(dropDownHeight);
        deliveryInput.setDropDownHeight(dropDownHeight);
        pickupInput.setText(prefs.getString(KEY_ROUTE_PICKUP_NAME, ""));
        deliveryInput.setText(prefs.getString(KEY_ROUTE_DELIVERY_NAME, ""));
        pickupInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (pickedPickupName != null && !pickedPickupName.equals(s.toString().trim())) {
                    pendingPickup = null;
                    pickedPickupName = null;
                }
            }
        });
        deliveryInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (pickedDeliveryName != null && !pickedDeliveryName.equals(s.toString().trim())) {
                    pendingDelivery = null;
                    pickedDeliveryName = null;
                }
                updateHistoryButtonsUi();
            }
        });
        deliveryHistoryButtons[0] = findViewById(R.id.btn_delivery_hist_0);
        deliveryHistoryButtons[1] = findViewById(R.id.btn_delivery_hist_1);
        deliveryHistoryButtons[2] = findViewById(R.id.btn_delivery_hist_2);
        deliveryHistoryButtons[3] = findViewById(R.id.btn_delivery_hist_3);
        loadDeliveryHistory();
        updateHistoryButtonsUi();
        findViewById(R.id.btn_pickup_map_pick).setOnClickListener(v ->
                launchMapPicker(REQ_PICKUP_MAP, pickupInput.getText().toString().trim(),
                        pendingPickup, KEY_ROUTE_PICKUP_NAME, KEY_ROUTE_PICKUP_LAT, KEY_ROUTE_PICKUP_LNG));
        findViewById(R.id.btn_delivery_map_pick).setOnClickListener(v ->
                launchMapPicker(REQ_DELIVERY_MAP, deliveryInput.getText().toString().trim(),
                        pendingDelivery, KEY_ROUTE_DELIVERY_NAME, KEY_ROUTE_DELIVERY_LAT, KEY_ROUTE_DELIVERY_LNG));
        // 调试/自动化入口：am start --es pickup 名称 --es delivery 名称
        Bundle extras = getIntent().getExtras();
        if (extras != null) {
            if (extras.getString("pickup") != null) {
                pickupInput.setText(extras.getString("pickup"));
            }
            if (extras.getString("delivery") != null) {
                deliveryInput.setText(extras.getString("delivery"));
            }
        }

        pickupLimitSpinner = findViewById(R.id.pref_pickup_limit_spinner);
        deliveryLimitSpinner = findViewById(R.id.pref_delivery_limit_spinner);
        angleLimitSpinner = findViewById(R.id.pref_angle_limit_spinner);
        bindSpinner(pickupLimitSpinner, R.array.route_pickup_limit_options);
        bindSpinner(deliveryLimitSpinner, R.array.route_delivery_limit_options);
        bindSpinner(angleLimitSpinner, R.array.route_corridor_width_options);
        pickupLimitSpinner.setSelection(indexFor(
                prefs.getInt(RouteTestActivity.KEY_PICKUP_LIMIT, RouteTestActivity.DEFAULT_PICKUP_LIMIT),
                PICKUP_LIMITS, 1));
        deliveryLimitSpinner.setSelection(indexFor(
                prefs.getInt(RouteTestActivity.KEY_DELIVERY_LIMIT, RouteTestActivity.DEFAULT_DELIVERY_LIMIT),
                DELIVERY_LIMITS, 1));
        angleLimitSpinner.setSelection(indexFor(
                prefs.getInt(KEY_CORRIDOR_WIDTH, DEFAULT_CORRIDOR_WIDTH),
                CORRIDOR_WIDTHS, 1));

        statusText = findViewById(R.id.pref_status);
        currentLocationText = findViewById(R.id.pref_current_location_text);
        CheckBox useLocationCheck = findViewById(R.id.pref_use_location_check);
        useLocationCheck.setChecked(prefs.getBoolean(KEY_ROUTE_USE_CUSTOM_PICKUP, false));
        useLocationCheck.setOnCheckedChangeListener((button, checked) -> {
            prefs.edit().putBoolean(KEY_ROUTE_USE_CUSTOM_PICKUP, checked).apply();
            OrderMonitorService.routePrefsDirty = true;
            if (!checked) {
                requestLocationAccess();
            } else {
                RiderLocation.get(this).stop();
            }
            refreshStatus();
            updateCurrentLocationDisplay();
        });
        saveButton = findViewById(R.id.btn_save_pref);
        clearButton = findViewById(R.id.btn_clear_pref);
        saveButton.setOnClickListener(v -> onSave());
        clearButton.setOnClickListener(v -> onClear());
        refreshStatus();
    }

    private final Runnable locationRefreshTask = new Runnable() {
        @Override
        public void run() {
            updateCurrentLocationDisplay();
            uiHandler.postDelayed(this, 2000L);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        if (RiderLocation.hasPermission(this)) {
            RiderLocation.get(this).ensureStarted();
        }
        uiHandler.removeCallbacks(locationRefreshTask);
        uiHandler.post(locationRefreshTask);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(locationRefreshTask);
    }

    private void updateCurrentLocationDisplay() {
        if (currentLocationText == null) return;
        if (!RiderLocation.hasPermission(this)) {
            currentLocationText.setText("当前定位：未授予位置权限");
            return;
        }
        RiderLocation rider = RiderLocation.get(this);
        RouteMatcher.GeoPoint pt = rider.latest();
        if (pt == null) {
            currentLocationText.setText("当前定位：正在获取位置...");
            return;
        }
        String addr = rider.latestAddress();
        String coords = String.format(java.util.Locale.CHINA, "%.6f, %.6f", pt.lat, pt.lng);
        if (addr != null && !addr.trim().isEmpty()) {
            currentLocationText.setText("当前定位：" + coords + "（" + addr.trim() + "）");
        } else {
            currentLocationText.setText("当前定位：" + coords + "（暂无地址描述）");
        }
    }

    /** 定位权限：前台权限弹窗申请；后台定位需到系统设置选“始终允许”。 */
    private void requestLocationAccess() {
        if (!RiderLocation.hasPermission(this)) {
            requestPermissions(new String[]{
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOCATION_PERMISSION);
            return;
        }
        askBackgroundLocationIfNeeded();
    }

    private void askBackgroundLocationIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= 29
                && checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "请在系统设置里把位置信息设为“始终允许”，切到蜂鸟后才能继续定位", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
        } else {
            RiderLocation.get(this).ensureStarted();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_LOCATION_PERMISSION) return;
        if (RiderLocation.hasPermission(this)) {
            askBackgroundLocationIfNeeded();
        } else {
            Toast.makeText(this, "未授予定位权限，将按固定线路判断", Toast.LENGTH_LONG).show();
        }
    }

    private void bind(AutoCompleteTextView input, PoiFilterAdapter adapter) {
        input.setAdapter(adapter);
        input.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) input.showDropDown();
        });
        // 选中下拉项时填入地点名，避免默认把对象 toString 塞进输入框。
        input.setOnItemClickListener((parent, view, position, id) -> {
            Poi poi = adapter.getItem(position);
            if (poi != null) {
                input.setText(poi.name);
                input.setSelection(poi.name.length());
            }
        });
    }

    private void bindSpinner(Spinner spinner, int arrayRes) {
        ArrayAdapter<CharSequence> adapter = ArrayAdapter.createFromResource(
                this, arrayRes, android.R.layout.simple_spinner_item);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
    }

    private void launchMapPicker(int requestCode, String currentName,
                                 RouteMatcher.GeoPoint pendingPoint,
                                 String savedNameKey, String savedLatKey, String savedLngKey) {
        Intent intent = new Intent(this, PoiPickerActivity.class);
        if (!TextUtils.isEmpty(currentName)) {
            intent.putExtra(PoiPickerActivity.EXTRA_NAME, currentName);
        }
        double lat = Double.NaN;
        double lng = Double.NaN;
        if (pendingPoint != null) {
            lat = pendingPoint.lat;
            lng = pendingPoint.lng;
        } else if (!TextUtils.isEmpty(currentName)
                && currentName.equals(prefs.getString(savedNameKey, ""))) {
            float savedLat = prefs.getFloat(savedLatKey, Float.NaN);
            float savedLng = prefs.getFloat(savedLngKey, Float.NaN);
            if (!Float.isNaN(savedLat) && !Float.isNaN(savedLng)) {
                lat = savedLat;
                lng = savedLng;
            }
        }
        if (!Double.isNaN(lat) && !Double.isNaN(lng)) {
            intent.putExtra(PoiPickerActivity.EXTRA_LAT, lat);
            intent.putExtra(PoiPickerActivity.EXTRA_LNG, lng);
        }
        startActivityForResult(intent, requestCode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        String name = data.getStringExtra(PoiPickerActivity.EXTRA_NAME);
        double lat = data.getDoubleExtra(PoiPickerActivity.EXTRA_LAT, Double.NaN);
        double lng = data.getDoubleExtra(PoiPickerActivity.EXTRA_LNG, Double.NaN);
        if (TextUtils.isEmpty(name) || Double.isNaN(lat) || Double.isNaN(lng)) {
            Toast.makeText(this, "未获取到选点坐标，请重试", Toast.LENGTH_SHORT).show();
            return;
        }
        RouteMatcher.GeoPoint point = new RouteMatcher.GeoPoint(lat, lng);
        if (requestCode == REQ_PICKUP_MAP) {
            pickupInput.setText(name);
            pendingPickup = point;
            pickedPickupName = name;
        } else if (requestCode == REQ_DELIVERY_MAP) {
            deliveryInput.setText(name);
            pendingDelivery = point;
            pickedDeliveryName = name;
        }
    }

    private void onSave() {
        String pickupName = pickupInput.getText().toString().trim();
        String deliveryName = deliveryInput.getText().toString().trim();
        boolean useCustomPickup = prefs.getBoolean(KEY_ROUTE_USE_CUSTOM_PICKUP, false);
        if (TextUtils.isEmpty(deliveryName)) {
            Toast.makeText(this, "请填写希望送货地址", Toast.LENGTH_SHORT).show();
            return;
        }
        if (TextUtils.isEmpty(pickupName) && useCustomPickup) {
            Toast.makeText(this, "请填写希望取货地址（或关闭开关使用当前位置）", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.edit()
                .putInt(RouteTestActivity.KEY_PICKUP_LIMIT,
                        selected(pickupLimitSpinner, RouteTestActivity.DEFAULT_PICKUP_LIMIT))
                .putInt(RouteTestActivity.KEY_DELIVERY_LIMIT,
                        selected(deliveryLimitSpinner, RouteTestActivity.DEFAULT_DELIVERY_LIMIT))
                .putInt(KEY_CORRIDOR_WIDTH,
                        selected(angleLimitSpinner, DEFAULT_CORRIDOR_WIDTH))
                .apply();
        statusText.setText("正在解析地址坐标，请稍候…");
        saveButton.setEnabled(false);
        clearButton.setEnabled(false);
        executor.execute(() -> {
            RouteGeocoder geocoder = new RouteGeocoder(this);
            final RouteMatcher.GeoPoint pickup = TextUtils.isEmpty(pickupName) ? null
                    : (pendingPickup != null ? pendingPickup : geocoder.resolve(pickupName));
            final RouteMatcher.GeoPoint delivery = pendingDelivery != null
                    ? pendingDelivery : geocoder.resolve(deliveryName);
            uiHandler.post(() -> onResolved(pickupName, deliveryName, pickup, delivery));
        });
    }

    private void onResolved(String pickupName, String deliveryName,
                            RouteMatcher.GeoPoint pickup, RouteMatcher.GeoPoint delivery) {
        saveButton.setEnabled(true);
        clearButton.setEnabled(true);
        boolean needPickup = !TextUtils.isEmpty(pickupName);
        if ((needPickup && pickup == null) || delivery == null) {
            String failed = (needPickup && pickup == null) ? "希望取货地址" : "希望送货地址";
            Toast.makeText(this, failed + "无法解析坐标：未在标记地点中且高德反查失败，"
                    + "请从已标记地点中选择或检查名称", Toast.LENGTH_LONG).show();
            refreshStatus();
            return;
        }
        SharedPreferences.Editor editor = prefs.edit()
                .putString(KEY_ROUTE_DELIVERY_NAME, deliveryName)
                .putFloat(KEY_ROUTE_DELIVERY_LAT, (float) delivery.lat)
                .putFloat(KEY_ROUTE_DELIVERY_LNG, (float) delivery.lng);
        if (needPickup) {
            editor.putString(KEY_ROUTE_PICKUP_NAME, pickupName)
                    .putFloat(KEY_ROUTE_PICKUP_LAT, (float) pickup.lat)
                    .putFloat(KEY_ROUTE_PICKUP_LNG, (float) pickup.lng);
        } else {
            editor.remove(KEY_ROUTE_PICKUP_NAME)
                    .remove(KEY_ROUTE_PICKUP_LAT)
                    .remove(KEY_ROUTE_PICKUP_LNG);
        }
        editor.apply();
        OrderMonitorService.routePrefsDirty = true;
        recordDeliveryHistory(deliveryName, delivery.lat, delivery.lng);
        updateHistoryButtonsUi();
        refreshStatus();
        Toast.makeText(this, "顺路设置已保存，后台开始按顺路条件比对", Toast.LENGTH_SHORT).show();
    }

    private void onClear() {
        prefs.edit()
                .remove(KEY_ROUTE_PICKUP_NAME)
                .remove(KEY_ROUTE_PICKUP_LAT)
                .remove(KEY_ROUTE_PICKUP_LNG)
                .remove(KEY_ROUTE_DELIVERY_NAME)
                .remove(KEY_ROUTE_DELIVERY_LAT)
                .remove(KEY_ROUTE_DELIVERY_LNG)
                .apply();
        OrderMonitorService.routePrefsDirty = true;
        pickupInput.setText("");
        deliveryInput.setText("");
        refreshStatus();
        Toast.makeText(this, "已清除顺路设置，恢复普通提醒逻辑", Toast.LENGTH_SHORT).show();
    }

    private void refreshStatus() {
        String pickupName = prefs.getString(KEY_ROUTE_PICKUP_NAME, "");
        String deliveryName = prefs.getString(KEY_ROUTE_DELIVERY_NAME, "");
        boolean useCustomPickup = prefs.getBoolean(KEY_ROUTE_USE_CUSTOM_PICKUP, false);
        if (TextUtils.isEmpty(deliveryName)
                || (TextUtils.isEmpty(pickupName) && useCustomPickup)) {
            statusText.setText("当前未设置顺路偏好：所有符合条件的订单都会按原逻辑提醒。");
            return;
        }
        float pickupLat = prefs.getFloat(KEY_ROUTE_PICKUP_LAT, Float.NaN);
        int pickupLimit = prefs.getInt(RouteTestActivity.KEY_PICKUP_LIMIT, RouteTestActivity.DEFAULT_PICKUP_LIMIT);
        int deliveryLimit = prefs.getInt(RouteTestActivity.KEY_DELIVERY_LIMIT, RouteTestActivity.DEFAULT_DELIVERY_LIMIT);
        int angleLimit = prefs.getInt(RouteTestActivity.KEY_ANGLE_LIMIT, RouteTestActivity.DEFAULT_ANGLE_LIMIT);
        StringBuilder sb = new StringBuilder();
        sb.append("已启用顺路比对：" + (char) 10);
        sb.append("希望取货：").append(useCustomPickup && !TextUtils.isEmpty(pickupName) ? pickupName : "当前位置（实时）").append((char) 10);
        sb.append("希望送货：").append(deliveryName).append((char) 10);
        sb.append("判定：取货差<=").append(pickupLimit).append("m，送货差<=").append(deliveryLimit)
                .append("m，夹角<").append(angleLimit).append("度");
        if (!TextUtils.isEmpty(pickupName) && Float.isNaN(pickupLat)) {
            sb.append("（坐标未保存，请重新保存）");
        }
        statusText.setText(sb.toString());
    }

    private void loadDeliveryHistory() {
        deliveryHistory.clear();
        deliveryHistory.addAll(loadDeliveryHistory(prefs));
        if (deliveryHistory.isEmpty()) {
            String savedName = prefs.getString(KEY_ROUTE_DELIVERY_NAME, "").trim();
            float savedLat = prefs.getFloat(KEY_ROUTE_DELIVERY_LAT, Float.NaN);
            float savedLng = prefs.getFloat(KEY_ROUTE_DELIVERY_LNG, Float.NaN);
            if (!TextUtils.isEmpty(savedName) && !Float.isNaN(savedLat) && !Float.isNaN(savedLng)) {
                deliveryHistory.add(new HistoryPoi(savedName, savedLat, savedLng, System.currentTimeMillis()));
                saveDeliveryHistory();
            }
        }
    }

    private static List<HistoryPoi> loadDeliveryHistory(SharedPreferences prefs) {
        List<HistoryPoi> list = new ArrayList<>();
        String raw = prefs.getString(KEY_ROUTE_DELIVERY_HISTORY, "");
        if (!TextUtils.isEmpty(raw)) {
            try {
                JSONArray array = new JSONArray(raw);
                for (int i = 0; i < array.length() && list.size() < MAX_DELIVERY_HISTORY; i++) {
                    JSONObject obj = array.optJSONObject(i);
                    if (obj == null) continue;
                    String name = obj.optString("name", "").trim();
                    double lat = obj.optDouble("lat", Double.NaN);
                    double lng = obj.optDouble("lng", Double.NaN);
                    long ts = obj.optLong("ts", 0L);
                    if (!TextUtils.isEmpty(name) && !Double.isNaN(lat) && !Double.isNaN(lng)) {
                        list.add(new HistoryPoi(name, lat, lng, ts));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return list;
    }

    private void saveDeliveryHistory() {
        saveDeliveryHistory(prefs, deliveryHistory);
    }

    private static void saveDeliveryHistory(SharedPreferences prefs, List<HistoryPoi> list) {
        JSONArray array = new JSONArray();
        for (HistoryPoi item : list) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("name", item.name);
                obj.put("lat", item.lat);
                obj.put("lng", item.lng);
                obj.put("ts", item.lastUsedAt);
                array.put(obj);
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putString(KEY_ROUTE_DELIVERY_HISTORY, array.toString()).apply();
    }

    /** 供外部（如详情页快捷设顺路）写入 4 槽位送货历史：命中同名原地更新，满 4 槽位替换最久未用的槽位。 */
    public static synchronized void recordDeliveryHistory(SharedPreferences prefs, String name, double lat, double lng) {
        String norm = GeoMath.normalizeName(name);
        if (TextUtils.isEmpty(norm)) return;
        List<HistoryPoi> list = loadDeliveryHistory(prefs);
        long now = System.currentTimeMillis();
        for (HistoryPoi item : list) {
            if (GeoMath.normalizeName(item.name).equals(norm)) {
                item.name = name;
                item.lat = lat;
                item.lng = lng;
                item.lastUsedAt = now;
                saveDeliveryHistory(prefs, list);
                return;
            }
        }
        if (list.size() < MAX_DELIVERY_HISTORY) {
            list.add(new HistoryPoi(name, lat, lng, now));
        } else {
            int oldestIdx = 0;
            for (int i = 1; i < list.size(); i++) {
                if (list.get(i).lastUsedAt < list.get(oldestIdx).lastUsedAt) {
                    oldestIdx = i;
                }
            }
            list.set(oldestIdx, new HistoryPoi(name, lat, lng, now));
        }
        saveDeliveryHistory(prefs, list);
    }

    private void recordDeliveryHistory(String name, double lat, double lng) {
        recordDeliveryHistory(prefs, name, lat, lng);
        loadDeliveryHistory();
    }

    private void updateHistoryButtonsUi() {
        String currentNorm = GeoMath.normalizeName(deliveryInput.getText().toString().trim());
        float density = getResources().getDisplayMetrics().density;
        int strokeSelected = Math.max(2, Math.round(1.5f * density));
        int strokeNormal = Math.max(1, Math.round(1f * density));
        for (int i = 0; i < MAX_DELIVERY_HISTORY; i++) {
            MaterialButton btn = deliveryHistoryButtons[i];
            if (btn == null) continue;
            if (i < deliveryHistory.size()) {
                HistoryPoi item = deliveryHistory.get(i);
                boolean selected = !currentNorm.isEmpty()
                        && currentNorm.equals(GeoMath.normalizeName(item.name));
                btn.setEnabled(true);
                btn.setText(item.name);
                if (selected) {
                    btn.setTextColor(0xFF1976D2);
                    btn.setStrokeColor(ColorStateList.valueOf(0xFF1976D2));
                    btn.setStrokeWidth(strokeSelected);
                    btn.setBackgroundTintList(ColorStateList.valueOf(0xFFE3F2FD));
                } else {
                    btn.setTextColor(0xFF424242);
                    btn.setStrokeColor(ColorStateList.valueOf(0xFFBDBDBD));
                    btn.setStrokeWidth(strokeNormal);
                    btn.setBackgroundTintList(ColorStateList.valueOf(0xFFFFFFFF));
                }
                btn.setOnClickListener(v -> onHistoryItemClick(item));
                btn.setOnLongClickListener(v -> {
                    deliveryHistory.remove(item);
                    saveDeliveryHistory();
                    updateHistoryButtonsUi();
                    Toast.makeText(this, "已移除历史地址：" + item.name, Toast.LENGTH_SHORT).show();
                    return true;
                });
            } else {
                btn.setEnabled(false);
                btn.setText("待记录");
                btn.setTextColor(0xFFBDBDBD);
                btn.setStrokeColor(ColorStateList.valueOf(0xFFE0E0E0));
                btn.setStrokeWidth(strokeNormal);
                btn.setBackgroundTintList(ColorStateList.valueOf(0xFFFAFAFA));
                btn.setOnClickListener(null);
                btn.setOnLongClickListener(null);
            }
        }
    }

    private void onHistoryItemClick(HistoryPoi item) {
        item.lastUsedAt = System.currentTimeMillis();
        saveDeliveryHistory();
        pickedDeliveryName = item.name;
        pendingDelivery = new RouteMatcher.GeoPoint(item.lat, item.lng);
        deliveryInput.setText(item.name, false);
        deliveryInput.setSelection(item.name.length());
        updateHistoryButtonsUi();

        String pickupName = pickupInput.getText().toString().trim();
        boolean useCustomPickup = prefs.getBoolean(KEY_ROUTE_USE_CUSTOM_PICKUP, false);
        if (TextUtils.isEmpty(pickupName) && useCustomPickup) {
            Toast.makeText(this, "已填入送货地址，请填写希望取货地址后保存", Toast.LENGTH_SHORT).show();
            return;
        }
        RouteMatcher.GeoPoint pickupPoint = pendingPickup;
        if (pickupPoint == null && !TextUtils.isEmpty(pickupName)
                && pickupName.equals(prefs.getString(KEY_ROUTE_PICKUP_NAME, ""))) {
            float savedLat = prefs.getFloat(KEY_ROUTE_PICKUP_LAT, Float.NaN);
            float savedLng = prefs.getFloat(KEY_ROUTE_PICKUP_LNG, Float.NaN);
            if (!Float.isNaN(savedLat) && !Float.isNaN(savedLng)) {
                pickupPoint = new RouteMatcher.GeoPoint(savedLat, savedLng);
            }
        }
        if (pickupPoint != null || TextUtils.isEmpty(pickupName)) {
            SharedPreferences.Editor editor = prefs.edit()
                    .putInt(RouteTestActivity.KEY_PICKUP_LIMIT,
                            selected(pickupLimitSpinner, RouteTestActivity.DEFAULT_PICKUP_LIMIT))
                    .putInt(RouteTestActivity.KEY_DELIVERY_LIMIT,
                            selected(deliveryLimitSpinner, RouteTestActivity.DEFAULT_DELIVERY_LIMIT))
                    .putInt(RouteTestActivity.KEY_ANGLE_LIMIT,
                            selected(angleLimitSpinner, RouteTestActivity.DEFAULT_ANGLE_LIMIT))
                    .putString(KEY_ROUTE_DELIVERY_NAME, item.name)
                    .putFloat(KEY_ROUTE_DELIVERY_LAT, (float) item.lat)
                    .putFloat(KEY_ROUTE_DELIVERY_LNG, (float) item.lng);
            if (pickupPoint != null) {
                editor.putString(KEY_ROUTE_PICKUP_NAME, pickupName)
                        .putFloat(KEY_ROUTE_PICKUP_LAT, (float) pickupPoint.lat)
                        .putFloat(KEY_ROUTE_PICKUP_LNG, (float) pickupPoint.lng);
            } else {
                editor.remove(KEY_ROUTE_PICKUP_NAME)
                        .remove(KEY_ROUTE_PICKUP_LAT)
                        .remove(KEY_ROUTE_PICKUP_LNG);
            }
            editor.apply();
            OrderMonitorService.routePrefsDirty = true;
            refreshStatus();
            Toast.makeText(this, "已切换希望送货：" + item.name, Toast.LENGTH_SHORT).show();
        } else {
            onSave();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    private static int selected(Spinner spinner, int fallback) {
        Object item = spinner.getSelectedItem();
        try {
            return Integer.parseInt(item.toString().trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int indexFor(int value, int[] options, int defaultIndex) {
        for (int i = 0; i < options.length; i++) {
            if (options[i] == value) return i;
        }
        return defaultIndex;
    }
}
