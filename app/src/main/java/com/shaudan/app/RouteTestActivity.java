package com.shaudan.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Button;
import android.widget.Filter;
import android.widget.Filterable;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.amap.api.maps.MapsInitializer;
import com.amap.api.services.core.AMapException;
import com.amap.api.services.core.LatLonPoint;
import com.amap.api.services.geocoder.GeocodeAddress;
import com.amap.api.services.geocoder.GeocodeQuery;
import com.amap.api.services.geocoder.GeocodeResult;
import com.amap.api.services.geocoder.GeocodeSearch;
import com.amap.api.services.geocoder.RegeocodeResult;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 顺路测试页：从已标记地点中选择两条订单线路（支持模糊搜索），
 * 按 取货距离 + 送货距离 + 线路夹角 判定是否顺路。
 */
public class RouteTestActivity extends AppCompatActivity
        implements GeocodeSearch.OnGeocodeSearchListener {

    public static final String KEY_PICKUP_LIMIT = "route_pickup_limit_meters";
    public static final String KEY_DELIVERY_LIMIT = "route_delivery_limit_meters";
    public static final String KEY_ANGLE_LIMIT = "route_angle_limit_degrees";
    public static final int DEFAULT_PICKUP_LIMIT = 1000;
    public static final int DEFAULT_DELIVERY_LIMIT = 2000;
    public static final int DEFAULT_ANGLE_LIMIT = 30;

    private static final int[] PICKUP_LIMITS = {500, 1000, 1500, 2000};
    private static final int[] DELIVERY_LIMITS = {1000, 2000, 3000, 4000, 5000, 6000, 7000, 8000, 9000, 10000};
    private static final int[] ANGLE_LIMITS = {15, 30, 45, 60};

    private AutoCompleteTextView r1PickupInput;
    private AutoCompleteTextView r1DeliveryInput;
    private AutoCompleteTextView r2PickupInput;
    private AutoCompleteTextView r2DeliveryInput;
    private Spinner pickupLimitSpinner;
    private Spinner deliveryLimitSpinner;
    private Spinner angleLimitSpinner;
    private TextView resultText;
    private PoiDb db;
    private final List<Poi> allPois = new ArrayList<>();
    private final Poi[] fieldPois = new Poi[4];
    private GeocodeSearch geocodeSearch;
    /** 反查区域：adcode（优先）或城市名；区县名用于给短名称加前缀。 */
    private String geocodeRegion = "";
    private String geocodeDistrict = "";

    /** 四个地址（订单1取货/送货、订单2取货/送货）的解析结果。 */
    private final String[] addresses = new String[4];
    private final List<RouteMatcher.GeoPoint> resolvedPoints = new ArrayList<>();
    private final List<String> resolvedSources = new ArrayList<>();
    private final StringBuilder resultBuilder = new StringBuilder();
    private int resolveIndex;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 高德 SDK 隐私合规声明。
        MapsInitializer.updatePrivacyShow(this, true, true);
        MapsInitializer.updatePrivacyAgree(this, true);
        setContentView(R.layout.activity_route_test);

        db = PoiDb.get(this);
        allPois.addAll(db.allPois());
        Collections.sort(allPois, (a, b) -> {
            int cmp = Collator.getInstance(Locale.CHINA).compare(a.name, b.name);
            return cmp != 0 ? cmp : Long.compare(a.id, b.id);
        });
        // 从标记地点里取工作区域（adcode 优先，其次城市名/区县名），用于短名称反查。
        for (Poi poi : allPois) {
            if (geocodeRegion.isEmpty() && poi.adcode != null && !poi.adcode.isEmpty()) {
                geocodeRegion = poi.adcode;
            }
            if (geocodeDistrict.isEmpty() && poi.district != null && !poi.district.isEmpty()) {
                geocodeDistrict = poi.district;
            }
            if (!geocodeRegion.isEmpty() && !geocodeDistrict.isEmpty()) break;
        }
        if (geocodeRegion.isEmpty()) {
            for (Poi poi : allPois) {
                if (poi.city != null && !poi.city.isEmpty()) {
                    geocodeRegion = poi.city;
                    break;
                }
            }
        }
        int dropDownHeight = Math.round(getResources().getDisplayMetrics().heightPixels * 0.5f);

        r1PickupInput = findViewById(R.id.route1_pickup);
        r1DeliveryInput = findViewById(R.id.route1_delivery);
        r2PickupInput = findViewById(R.id.route2_pickup);
        r2DeliveryInput = findViewById(R.id.route2_delivery);
        // 每个输入框用独立的 adapter 副本，过滤时不会清空 allPois（标记点匹配源）。
        bind(r1PickupInput, new PoiFilterAdapter(this, new ArrayList<>(allPois)), 0);
        bind(r1DeliveryInput, new PoiFilterAdapter(this, new ArrayList<>(allPois)), 1);
        bind(r2PickupInput, new PoiFilterAdapter(this, new ArrayList<>(allPois)), 2);
        bind(r2DeliveryInput, new PoiFilterAdapter(this, new ArrayList<>(allPois)), 3);
        for (AutoCompleteTextView input : new AutoCompleteTextView[]{
                r1PickupInput, r1DeliveryInput, r2PickupInput, r2DeliveryInput}) {
            input.setDropDownHeight(dropDownHeight);
        }

        // 调试/自动化入口：am start --es r1p 名称 ... r1d/r2p/r2d
        Bundle extras = getIntent().getExtras();
        if (extras != null) {
            setIfPresent(extras, "r1p", r1PickupInput);
            setIfPresent(extras, "r1d", r1DeliveryInput);
            setIfPresent(extras, "r2p", r2PickupInput);
            setIfPresent(extras, "r2d", r2DeliveryInput);
        } else {
            // 顺手预填常用测试地点，方便直接点开始匹配。
            preset(r1PickupInput, "休闲广场");
            preset(r1DeliveryInput, "金葵佳苑");
            preset(r2PickupInput, "休闲广场");
            preset(r2DeliveryInput, "大众洋房新村");
        }

        pickupLimitSpinner = findViewById(R.id.pickup_limit_spinner);
        deliveryLimitSpinner = findViewById(R.id.delivery_limit_spinner);
        angleLimitSpinner = findViewById(R.id.angle_limit_spinner);
        bindSpinner(pickupLimitSpinner, R.array.route_pickup_limit_options);
        bindSpinner(deliveryLimitSpinner, R.array.route_delivery_limit_options);
        bindSpinner(angleLimitSpinner, R.array.route_angle_limit_options);
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        pickupLimitSpinner.setSelection(indexFor(
                prefs.getInt(KEY_PICKUP_LIMIT, DEFAULT_PICKUP_LIMIT), PICKUP_LIMITS, 1));
        deliveryLimitSpinner.setSelection(indexFor(
                prefs.getInt(KEY_DELIVERY_LIMIT, DEFAULT_DELIVERY_LIMIT), DELIVERY_LIMITS, 1));
        angleLimitSpinner.setSelection(indexFor(
                prefs.getInt(KEY_ANGLE_LIMIT, DEFAULT_ANGLE_LIMIT), ANGLE_LIMITS, 1));

        try {
            geocodeSearch = new GeocodeSearch(this);
            geocodeSearch.setOnGeocodeSearchListener(this);
        } catch (AMapException e) {
            Toast.makeText(this, "地址反查服务初始化失败", Toast.LENGTH_SHORT).show();
        }

        Button matchBtn = findViewById(R.id.btn_route_match);
        matchBtn.setOnClickListener(v -> onMatch());
        resultText = findViewById(R.id.route_result);
    }

    private void bind(AutoCompleteTextView input, PoiFilterAdapter adapter, int index) {
        input.setAdapter(adapter);
        input.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) input.showDropDown();
        });
        input.setOnItemClickListener((parent, view, position, id) -> {
            Poi poi = adapter.getItem(position);
            if (poi != null) {
                fieldPois[index] = poi;
                input.setText(poi.name);
                input.setSelection(poi.name.length());
            }
        });
    }

    private void setIfPresent(Bundle extras, String key, AutoCompleteTextView input) {
        String value = extras.getString(key);
        if (value != null) input.setText(value);
    }

    private void preset(AutoCompleteTextView input, String name) {
        for (Poi poi : allPois) {
            if (poi.name.equals(name)) {
                input.setText(poi.name);
                return;
            }
        }
    }

    private void bindSpinner(Spinner spinner, int arrayRes) {
        ArrayAdapter<CharSequence> adapter = ArrayAdapter.createFromResource(
                this, arrayRes, android.R.layout.simple_spinner_item);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
    }

    private void onMatch() {
        addresses[0] = r1PickupInput.getText().toString().trim();
        addresses[1] = r1DeliveryInput.getText().toString().trim();
        addresses[2] = r2PickupInput.getText().toString().trim();
        addresses[3] = r2DeliveryInput.getText().toString().trim();
        for (int i = 0; i < 4; i++) {
            if (TextUtils.isEmpty(addresses[i])) {
                Toast.makeText(this, "请填齐两条订单的取货/送货地址", Toast.LENGTH_SHORT).show();
                return;
            }
            // 下拉选择的直接用标记点；手动输入/搜索未点选的按名字兜底。
            if (fieldPois[i] == null) {
                fieldPois[i] = RouteMatcher.findMarkedPoi(allPois, addresses[i]);
            }

        }
        SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        prefs.edit()
                .putInt(KEY_PICKUP_LIMIT, selected(pickupLimitSpinner, DEFAULT_PICKUP_LIMIT))
                .putInt(KEY_DELIVERY_LIMIT, selected(deliveryLimitSpinner, DEFAULT_DELIVERY_LIMIT))
                .putInt(KEY_ANGLE_LIMIT, selected(angleLimitSpinner, DEFAULT_ANGLE_LIMIT))
                .apply();
        resultBuilder.setLength(0);
        resultText.setText("");
        resolvedPoints.clear();
        resolvedSources.clear();
        resolveIndex = 0;
        resumeResolve();
    }

    /** 顺序解析四个地址：优先用标记点坐标，未命中再走高德反查。 */
    private void resumeResolve() {
        while (resolveIndex < 4) {
            String address = addresses[resolveIndex];
            Poi poi = fieldPois[resolveIndex];
            if (poi != null) {
                resolvedPoints.add(new RouteMatcher.GeoPoint(poi.lat, poi.lng));
                resolvedSources.add("标记点：" + poi.name);
                resolveIndex++;
                continue;
            }
            try {
                String queryText = geocodeDistrict.isEmpty() || address.contains(geocodeDistrict)
                        ? address : geocodeDistrict + address;
                GeocodeQuery query = new GeocodeQuery(queryText, geocodeRegion);
                geocodeSearch.getFromLocationNameAsyn(query);
                return;
            } catch (Exception e) {
                resolvedPoints.add(null);
                resolvedSources.add("反查失败");
                resolveIndex++;
            }
        }
        evaluate();
    }

    @Override
    public void onGeocodeSearched(GeocodeResult result, int rcode) {
        if (resolveIndex >= 4) return;
        if (rcode != 1000 || result == null || result.getGeocodeAddressList() == null
                || result.getGeocodeAddressList().isEmpty()) {
            resolvedPoints.add(null);
            resolvedSources.add("反查失败");
        } else {
            GeocodeAddress geocodeAddress = result.getGeocodeAddressList().get(0);
            LatLonPoint point = geocodeAddress.getLatLonPoint();
            if (point == null) {
                resolvedPoints.add(null);
                resolvedSources.add("反查失败");
            } else {
                resolvedPoints.add(new RouteMatcher.GeoPoint(
                        point.getLatitude(), point.getLongitude()));
                resolvedSources.add("高德反查");
            }
        }
        resolveIndex++;
        resumeResolve();
    }

    @Override
    public void onRegeocodeSearched(RegeocodeResult result, int rcode) {
    }

    private void evaluate() {
        String[] labels = {"订单1取货", "订单1送货", "订单2取货", "订单2送货"};
        for (int i = 0; i < 4; i++) {
            append(labels[i] + "：" + addresses[i] + "（" + resolvedSources.get(i) + "）");
        }
        boolean anyNull = false;
        for (int i = 0; i < 4; i++) {
            if (resolvedPoints.get(i) == null) anyNull = true;
        }
        if (anyNull) {
            append("");
            append("部分地址无法解析，无法判定");
            resultText.setText(resultBuilder.toString());
            return;
        }
        RouteMatcher.Route route1 = new RouteMatcher.Route(
                resolvedPoints.get(0), resolvedPoints.get(1));
        RouteMatcher.Route route2 = new RouteMatcher.Route(
                resolvedPoints.get(2), resolvedPoints.get(3));
        int pickupLimit = selected(pickupLimitSpinner, DEFAULT_PICKUP_LIMIT);
        int deliveryLimit = selected(deliveryLimitSpinner, DEFAULT_DELIVERY_LIMIT);
        int angleLimit = selected(angleLimitSpinner, DEFAULT_ANGLE_LIMIT);
        RouteMatcher.CompareResult cr = RouteMatcher.compare(
                route1, route2, pickupLimit, deliveryLimit, angleLimit);
        append("");
        append("取货距离：" + formatDistance(cr.pickupMeters)
                + (cr.pickupOk ? "（≤ " + pickupLimit + "m ✅）" : "（> " + pickupLimit + "m ❌）"));
        append("送货距离：" + formatDistance(cr.deliveryMeters)
                + (cr.deliveryOk ? "（≤ " + deliveryLimit + "m ✅）" : "（> " + deliveryLimit + "m ❌）"));
        if (cr.angleDegrees < 0) {
            append("线路夹角：线路过短，无法计算（不拦截）");
        } else {
            append(String.format(Locale.CHINA, "线路夹角：%.1f°", cr.angleDegrees)
                    + (cr.angleOk ? "（< " + angleLimit + "° ✅）" : "（≥ " + angleLimit + "° ❌）"));
        }
        append("");
        append(cr.matched ? "结论：顺路 ✔" : "结论：不顺路 ✘");
        resultText.setText(resultBuilder.toString());
    }

    private void append(String line) {
        if (resultBuilder.length() > 0) {
            resultBuilder.append((char) 10);
        }
        resultBuilder.append(line);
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

    private static String formatDistance(double meters) {
        if (meters < 1000) {
            return Math.round(meters) + "m";
        }
        return String.format(Locale.CHINA, "%.1fkm", meters / 1000);
    }

    /** 可模糊搜索的标记地点适配器：按名称/归一化名称/区县包含匹配。 */
    private static class PoiFilterAdapter extends ArrayAdapter<Poi> implements Filterable {

        private final List<Poi> allItems;

        PoiFilterAdapter(Context context, List<Poi> items) {
            super(context, 0, items);
            allItems = new ArrayList<>(items);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView tv = (TextView) (convertView != null ? convertView
                    : new TextView(getContext()));
            tv.setTextSize(15);
            tv.setPadding(dp(getContext(), 8), dp(getContext(), 8),
                    dp(getContext(), 8), dp(getContext(), 8));
            Poi poi = getItem(position);
            String region = poi.regionLabel();
            tv.setText(region.isEmpty() ? poi.name : poi.name + "（" + region + "）");
            return tv;
        }

        @Override
        public Filter getFilter() {
            return new Filter() {
                @Override
                protected FilterResults performFiltering(CharSequence constraint) {
                    String keyword = constraint == null ? "" : constraint.toString().trim();
                    String lower = keyword.toLowerCase(Locale.ROOT);
                    String norm = GeoMath.normalizeName(keyword).toLowerCase(Locale.ROOT);
                    FilterResults results = new FilterResults();
                    List<Poi> filtered = new ArrayList<>();
                    for (Poi poi : allItems) {
                        if (matches(poi, lower, norm)) {
                            filtered.add(poi);
                        }
                    }
                    results.values = filtered;
                    results.count = filtered.size();
                    return results;
                }

                @Override
                protected void publishResults(CharSequence constraint, FilterResults results) {
                    clear();
                    if (results.values != null) {
                        for (Object poi : (List<?>) results.values) {
                            add((Poi) poi);
                        }
                    }
                    notifyDataSetChanged();
                }
            };
        }

        private boolean matches(Poi poi, String lower, String norm) {
            if (poi.name != null && poi.name.toLowerCase(Locale.ROOT).contains(lower)) {
                return true;
            }
            if (!norm.isEmpty()) {
                String normName = GeoMath.normalizeName(poi.name).toLowerCase(Locale.ROOT);
                if (normName.contains(norm)) {
                    return true;
                }
            }
            String region = poi.regionLabel();
            return region != null && region.toLowerCase(Locale.ROOT).contains(lower);
        }

        private static int dp(Context context, int value) {
            return Math.round(value * context.getResources().getDisplayMetrics().density);
        }
    }
}
