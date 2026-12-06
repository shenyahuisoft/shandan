package com.shaudan.app;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.amap.api.maps.MapsInitializer;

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

    private static final int REQ_PICKUP_MAP = 1001;
    private static final int REQ_DELIVERY_MAP = 1002;

    private static final int[] PICKUP_LIMITS = {500, 1000, 1500, 2000};
    private static final int[] DELIVERY_LIMITS = {1000, 2000, 3000, 4000};
    private static final int[] ANGLE_LIMITS = {15, 30, 45, 60};

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs;
    private AutoCompleteTextView pickupInput;
    private AutoCompleteTextView deliveryInput;
    private Spinner pickupLimitSpinner;
    private Spinner deliveryLimitSpinner;
    private Spinner angleLimitSpinner;
    private TextView statusText;
    private TextView saveButton;
    private TextView clearButton;
    /** 地图选点返回的坐标；输入框文字被改掉后自动失效。 */
    private RouteMatcher.GeoPoint pendingPickup;
    private RouteMatcher.GeoPoint pendingDelivery;
    private String pickedPickupName;
    private String pickedDeliveryName;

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
            }
        });
        findViewById(R.id.btn_pickup_map_pick).setOnClickListener(v ->
                startActivityForResult(new Intent(this, PoiPickerActivity.class), REQ_PICKUP_MAP));
        findViewById(R.id.btn_delivery_map_pick).setOnClickListener(v ->
                startActivityForResult(new Intent(this, PoiPickerActivity.class), REQ_DELIVERY_MAP));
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
        bindSpinner(angleLimitSpinner, R.array.route_angle_limit_options);
        pickupLimitSpinner.setSelection(indexFor(
                prefs.getInt(RouteTestActivity.KEY_PICKUP_LIMIT, RouteTestActivity.DEFAULT_PICKUP_LIMIT),
                PICKUP_LIMITS, 1));
        deliveryLimitSpinner.setSelection(indexFor(
                prefs.getInt(RouteTestActivity.KEY_DELIVERY_LIMIT, RouteTestActivity.DEFAULT_DELIVERY_LIMIT),
                DELIVERY_LIMITS, 1));
        angleLimitSpinner.setSelection(indexFor(
                prefs.getInt(RouteTestActivity.KEY_ANGLE_LIMIT, RouteTestActivity.DEFAULT_ANGLE_LIMIT),
                ANGLE_LIMITS, 1));

        statusText = findViewById(R.id.pref_status);
        saveButton = findViewById(R.id.btn_save_pref);
        clearButton = findViewById(R.id.btn_clear_pref);
        saveButton.setOnClickListener(v -> onSave());
        clearButton.setOnClickListener(v -> onClear());
        refreshStatus();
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
        if (TextUtils.isEmpty(pickupName) || TextUtils.isEmpty(deliveryName)) {
            Toast.makeText(this, "请填写希望取货/送货地址", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.edit()
                .putInt(RouteTestActivity.KEY_PICKUP_LIMIT,
                        selected(pickupLimitSpinner, RouteTestActivity.DEFAULT_PICKUP_LIMIT))
                .putInt(RouteTestActivity.KEY_DELIVERY_LIMIT,
                        selected(deliveryLimitSpinner, RouteTestActivity.DEFAULT_DELIVERY_LIMIT))
                .putInt(RouteTestActivity.KEY_ANGLE_LIMIT,
                        selected(angleLimitSpinner, RouteTestActivity.DEFAULT_ANGLE_LIMIT))
                .apply();
        statusText.setText("正在解析地址坐标，请稍候…");
        saveButton.setEnabled(false);
        clearButton.setEnabled(false);
        executor.execute(() -> {
            RouteGeocoder geocoder = new RouteGeocoder(this);
            final RouteMatcher.GeoPoint pickup = pendingPickup != null
                    ? pendingPickup : geocoder.resolve(pickupName);
            final RouteMatcher.GeoPoint delivery = pendingDelivery != null
                    ? pendingDelivery : geocoder.resolve(deliveryName);
            uiHandler.post(() -> onResolved(pickupName, deliveryName, pickup, delivery));
        });
    }

    private void onResolved(String pickupName, String deliveryName,
                            RouteMatcher.GeoPoint pickup, RouteMatcher.GeoPoint delivery) {
        saveButton.setEnabled(true);
        clearButton.setEnabled(true);
        if (pickup == null || delivery == null) {
            String failed = pickup == null ? "希望取货地址" : "希望送货地址";
            Toast.makeText(this, failed + "无法解析坐标：未在标记地点中且高德反查失败，"
                    + "请从已标记地点中选择或检查名称", Toast.LENGTH_LONG).show();
            refreshStatus();
            return;
        }
        prefs.edit()
                .putString(KEY_ROUTE_PICKUP_NAME, pickupName)
                .putFloat(KEY_ROUTE_PICKUP_LAT, (float) pickup.lat)
                .putFloat(KEY_ROUTE_PICKUP_LNG, (float) pickup.lng)
                .putString(KEY_ROUTE_DELIVERY_NAME, deliveryName)
                .putFloat(KEY_ROUTE_DELIVERY_LAT, (float) delivery.lat)
                .putFloat(KEY_ROUTE_DELIVERY_LNG, (float) delivery.lng)
                .apply();
        OrderMonitorService.routePrefsDirty = true;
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
        if (TextUtils.isEmpty(pickupName) || TextUtils.isEmpty(deliveryName)) {
            statusText.setText("当前未设置顺路偏好：所有符合条件的订单都会按原逻辑提醒。");
            return;
        }
        float pickupLat = prefs.getFloat(KEY_ROUTE_PICKUP_LAT, Float.NaN);
        float pickupLng = prefs.getFloat(KEY_ROUTE_PICKUP_LNG, Float.NaN);
        float deliveryLat = prefs.getFloat(KEY_ROUTE_DELIVERY_LAT, Float.NaN);
        float deliveryLng = prefs.getFloat(KEY_ROUTE_DELIVERY_LNG, Float.NaN);
        int pickupLimit = prefs.getInt(RouteTestActivity.KEY_PICKUP_LIMIT, RouteTestActivity.DEFAULT_PICKUP_LIMIT);
        int deliveryLimit = prefs.getInt(RouteTestActivity.KEY_DELIVERY_LIMIT, RouteTestActivity.DEFAULT_DELIVERY_LIMIT);
        int angleLimit = prefs.getInt(RouteTestActivity.KEY_ANGLE_LIMIT, RouteTestActivity.DEFAULT_ANGLE_LIMIT);
        StringBuilder sb = new StringBuilder();
        sb.append("已启用顺路比对：" + (char) 10);
        sb.append("希望取货：").append(pickupName).append((char) 10);
        sb.append("希望送货：").append(deliveryName).append((char) 10);
        sb.append("判定：取货差<=").append(pickupLimit).append("m，送货差<=").append(deliveryLimit)
                .append("m，夹角<").append(angleLimit).append("度");
        if (Float.isNaN(pickupLat)) {
            sb.append("（坐标未保存，请重新保存）");
        }
        statusText.setText(sb.toString());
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
