package com.shaudan.app;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import com.amap.api.location.AMapLocation;
import com.amap.api.location.AMapLocationClient;
import com.amap.api.location.AMapLocationClientOption;
import com.amap.api.location.AMapLocationListener;
import com.amap.api.maps.AMap;
import com.amap.api.maps.CameraUpdateFactory;
import com.amap.api.maps.MapsInitializer;
import com.amap.api.maps.MapView;
import com.amap.api.maps.model.LatLng;
import com.amap.api.maps.model.Marker;
import com.amap.api.maps.model.MarkerOptions;
import com.amap.api.maps.model.MyLocationStyle;
import com.amap.api.services.core.AMapException;
import com.amap.api.services.core.LatLonPoint;
import com.amap.api.services.core.PoiItem;
import com.amap.api.services.geocoder.GeocodeResult;
import com.amap.api.services.geocoder.GeocodeSearch;
import com.amap.api.services.geocoder.RegeocodeAddress;
import com.amap.api.services.geocoder.RegeocodeQuery;
import com.amap.api.services.geocoder.RegeocodeResult;
import com.amap.api.services.poisearch.PoiResult;
import com.amap.api.services.poisearch.PoiSearch;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 顺路地点管理页：内置高德地图，手动标记小区/大厦/商家。
 * 支持两种标记方式：关键词搜索选中、地图点选反查；标记时自动去重。
 */
public class PoiManageActivity extends AppCompatActivity
        implements PoiSearch.OnPoiSearchListener,
        GeocodeSearch.OnGeocodeSearchListener,
        AMapLocationListener {

    private static final int REQ_LOCATION = 3001;
    /** 坐标重复判定半径：50 米内视为同一地点。 */
    private static final int DUPLICATE_RADIUS_METERS = 50;

    private MapView mapView;
    private AMap aMap;
    private EditText searchInput;
    private EditText filterInput;
    private TextView summaryText;
    private LinearLayout poiList;
    private PoiDb db;
    private List<Poi> cachedPois = new ArrayList<>();
    private GeocodeSearch geocodeSearch;
    private AMapLocationClient locationClient;
    private LatLng lastTapPoint;
    private LatLng lastKnownLoc;
    private String lastKnownCity;
    private final Collator poiCollator = Collator.getInstance(Locale.CHINA);
    private final Map<Long, Marker> markerByPoiId = new HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 高德 SDK 隐私合规：个人自用工具，直接声明已同意，否则地图/搜索接口不可用。
        MapsInitializer.updatePrivacyShow(this, true, true);
        MapsInitializer.updatePrivacyAgree(this, true);
        setContentView(R.layout.activity_poi_manage);

        db = PoiDb.get(this);
        mapView = findViewById(R.id.poi_map);
        mapView.onCreate(savedInstanceState);
        aMap = mapView.getMap();
        aMap.getUiSettings().setZoomControlsEnabled(true);
        aMap.setOnMapClickListener(latLng -> {
            lastTapPoint = latLng;
            regeocode(latLng);
        });
        // 长按地图同样快速新增标记（点选与长按都走反查+确认弹窗）。
        aMap.setOnMapLongClickListener(latLng -> {
            lastTapPoint = latLng;
            regeocode(latLng);
        });
        // 点击地图上的已有标记点，直接打开编辑地名弹窗。
        aMap.setOnMarkerClickListener(marker -> {
            Object tag = marker.getObject();
            if (tag instanceof Poi) {
                showEditPoiDialog((Poi) tag);
                return true;
            }
            return false;
        });

        searchInput = findViewById(R.id.poi_search_input);
        filterInput = findViewById(R.id.poi_filter_input);
        filterInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                loadPois();
            }
        });
        summaryText = findViewById(R.id.poi_summary);
        poiList = findViewById(R.id.poi_list);

        Button searchBtn = findViewById(R.id.poi_search_btn);
        searchBtn.setOnClickListener(v -> searchPoi(searchInput.getText().toString()));

        Button locateBtn = findViewById(R.id.poi_locate_btn);
        locateBtn.setOnClickListener(v -> locateToCurrent());

        // 地图右下角悬浮按钮：刷新到我的定位。
        ImageButton relocateBtn = findViewById(R.id.poi_relocate_btn);
        relocateBtn.setOnClickListener(v -> locateToCurrent());

        try {
            geocodeSearch = new GeocodeSearch(this);
            geocodeSearch.setOnGeocodeSearchListener(this);
        } catch (AMapException e) {
            Toast.makeText(this, "反查服务初始化失败", Toast.LENGTH_SHORT).show();
        }

        loadPois();
        // 进页面默认自动定位，把当前位置初始化到地图中心。
        autoLocateOnOpen();
    }

    /** 页面打开时自动定位：有权限直接定位，无权限先请求。 */
    private void autoLocateOnOpen() {
        boolean hasFine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean hasCoarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!hasFine && !hasCoarse) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION},
                    REQ_LOCATION);
            return;
        }
        startLocation();
    }

    /** 关键词搜索小区/大厦/商家，结果弹窗选择。 */
    private void searchPoi(String keyword) {
        String queryText = keyword == null ? "" : keyword.trim();
        if (TextUtils.isEmpty(queryText)) {
            Toast.makeText(this, "请输入地点名称", Toast.LENGTH_SHORT).show();
            return;
        }
        hideKeyboard();
        try {
            // 限定当前定位城市，避免全国同名地点混在一起。
            String city = lastKnownCity == null ? "" : lastKnownCity;
            PoiSearch.Query query = new PoiSearch.Query(queryText, "", city);
            query.setPageSize(20);
            query.setPageNum(0);
            PoiSearch poiSearch = new PoiSearch(this, query);
            poiSearch.setOnPoiSearchListener(this);
            poiSearch.searchPOIAsyn();
        } catch (AMapException e) {
            Toast.makeText(this, "搜索初始化失败：" + e.getErrorMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 点选地图后反查附近地点信息。 */
    private void regeocode(LatLng latLng) {
        RegeocodeQuery query = new RegeocodeQuery(
                new LatLonPoint(latLng.latitude, latLng.longitude),
                200, GeocodeSearch.AMAP);
        geocodeSearch.getFromLocationAsyn(query);
    }

    /** 定位到当前位置（需要定位权限）。 */
    private void locateToCurrent() {
        boolean hasFine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean hasCoarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!hasFine && !hasCoarse) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION},
                    REQ_LOCATION);
            return;
        }
        startLocation();
    }

    private void startLocation() {
        try {
            // 打开系统定位图层，显示蓝色定位点。
            if (aMap != null && !aMap.isMyLocationEnabled()) {
                MyLocationStyle style = new MyLocationStyle();
                style.myLocationType(MyLocationStyle.LOCATION_TYPE_LOCATE);
                style.showMyLocation(true);
                aMap.setMyLocationStyle(style);
                aMap.setMyLocationEnabled(true);
            }
            if (locationClient == null) {
                locationClient = new AMapLocationClient(this);
                AMapLocationClientOption option = new AMapLocationClientOption();
                option.setLocationMode(AMapLocationClientOption.AMapLocationMode.Hight_Accuracy);
                option.setOnceLocation(true);
                option.setNeedAddress(true);
                locationClient.setLocationOption(option);
                locationClient.setLocationListener(this);
            }
            locationClient.startLocation();
            Toast.makeText(this, "正在定位…", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "定位初始化失败", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_LOCATION) return;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            startLocation();
        } else {
            Toast.makeText(this, "未授予定位权限，可手动拖动地图", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onPoiSearched(PoiResult result, int rcode) {
        if (rcode != 1000 || result == null || result.getPois() == null
                || result.getPois().isEmpty()) {
            Toast.makeText(this, "未找到相关地点，试试更完整的小区名", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<PoiItem> items = result.getPois();
        View view = getLayoutInflater().inflate(R.layout.dialog_poi_picker, null);
        ListView list = view.findViewById(R.id.poi_pick_list);
        ArrayAdapter<PoiItem> adapter = new ArrayAdapter<PoiItem>(this, 0, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View row = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_poi_pick, parent, false);
                PoiItem item = getItem(position);
                TextView title = row.findViewById(R.id.pick_poi_title);
                TextView addr = row.findViewById(R.id.pick_poi_addr);
                TextView dist = row.findViewById(R.id.pick_poi_dist);
                title.setText(item.getTitle());
                addr.setText(buildAddressLine(item));
                LatLonPoint point = item.getLatLonPoint();
                if (lastKnownLoc != null && point != null) {
                    double meters = GeoMath.haversineMeters(
                            lastKnownLoc.latitude, lastKnownLoc.longitude,
                            point.getLatitude(), point.getLongitude());
                    dist.setText(formatDistance(meters));
                    dist.setVisibility(View.VISIBLE);
                } else {
                    dist.setVisibility(View.GONE);
                }
                return row;
            }
        };
        list.setAdapter(adapter);
        // 最多展示 6 行，超出可滚动，避免弹窗过高。
        int rows = Math.min(items.size(), 6);
        list.getLayoutParams().height = dp(rows * 80);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(view)
                .setNegativeButton("取消", null)
                .create();
        list.setOnItemClickListener((parent, v, pos, id) -> {
            savePoi(fromPoiItem(items.get(pos)));
            dialog.dismiss();
        });
        dialog.show();
    }

    /** 列表行第二行：类型 · 地址，缺失时回退到省市区。 */
    private String buildAddressLine(PoiItem item) {
        String type = safe(item.getTypeDes());
        if (type.contains(";")) {
            type = type.substring(0, type.indexOf(';'));
        }
        String snippet = safe(item.getSnippet());
        if (!type.isEmpty() && !snippet.isEmpty()) {
            return type + " · " + snippet;
        }
        if (!snippet.isEmpty()) {
            return snippet;
        }
        String region = safe(item.getCityName()) + safe(item.getAdName());
        return region.isEmpty() ? "地址未知" : region;
    }

    /** 距离格式化：1 公里内显示米，以上显示公里。 */
    private String formatDistance(double meters) {
        if (meters < 1000) {
            return Math.round(meters) + "m";
        }
        return String.format(Locale.CHINA, "%.1fkm", meters / 1000);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onGeocodeSearched(GeocodeResult result, int rcode) {
    }

    @Override
    public void onPoiItemSearched(PoiItem item, int rcode) {
    }

    @Override
    public void onRegeocodeSearched(RegeocodeResult result, int rcode) {
        if (rcode != 1000 || result == null || result.getRegeocodeAddress() == null) {
            Toast.makeText(this, "该位置反查失败，请改用搜索", Toast.LENGTH_SHORT).show();
            return;
        }
        if (lastTapPoint == null) return;
        RegeocodeAddress address = result.getRegeocodeAddress();
        showTapDialog(shortNameHint(address), address, lastTapPoint);
    }

    /**
     * 生成默认短名，方便后续顺路匹配：优先附近 POI 短名，其次小区/建筑名，
     * 最后才用完整地址并去掉省市前缀。
     */
    private String shortNameHint(RegeocodeAddress address) {
        if (address.getPois() != null && !address.getPois().isEmpty()) {
            String poiTitle = safe(address.getPois().get(0).getTitle());
            if (!poiTitle.isEmpty()) {
                return poiTitle;
            }
        }
        String neighborhood = safe(address.getNeighborhood());
        if (!neighborhood.isEmpty()) {
            return stripRegionPrefix(neighborhood, address);
        }
        String building = safe(address.getBuilding());
        if (!building.isEmpty()) {
            return stripRegionPrefix(building, address);
        }
        return stripRegionPrefix(safe(address.getFormatAddress()), address);
    }

    /** 去掉开头重复的省/市/区/镇前缀，让默认名更短。 */
    private String stripRegionPrefix(String text, RegeocodeAddress address) {
        String t = text.trim();
        String[] prefixes = {
                safe(address.getProvince()),
                safe(address.getCity()),
                safe(address.getDistrict()),
                safe(address.getTownship())
        };
        for (String prefix : prefixes) {
            if (!prefix.isEmpty() && t.startsWith(prefix)) {
                t = t.substring(prefix.length());
            }
        }
        return t.trim();
    }

    /** 地图点选后的确认弹窗：可修改名称，自动带出省市区与经纬度。 */
    private void showTapDialog(String hint, RegeocodeAddress address, LatLng point) {
        View view = getLayoutInflater().inflate(R.layout.dialog_mark_poi, null);
        EditText nameInput = view.findViewById(R.id.mark_name_input);
        CheckBox noElevatorBox = view.findViewById(R.id.mark_no_elevator);
        TextView infoText = view.findViewById(R.id.mark_info_text);
        nameInput.setText(hint == null ? "" : hint);
        nameInput.setSelection(nameInput.getText().length());
        noElevatorBox.setChecked(false);
        infoText.setText("省市区：" + regionText(address)
                + "\n经纬度：" + String.format(Locale.CHINA, "%.6f, %.6f", point.latitude, point.longitude)
                + "\n详细地址：" + safe(address.getFormatAddress()));
        // 复制地址：一键把详细地址拷到剪贴板。
        TextView copyAddr = view.findViewById(R.id.mark_copy_addr);
        copyAddr.setOnClickListener(v -> {
            String addr = safe(address.getFormatAddress());
            if (addr.isEmpty()) {
                addr = infoText.getText().toString();
            }
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("详细地址", addr));
            Toast.makeText(this, "已复制地址", Toast.LENGTH_SHORT).show();
        });
        new AlertDialog.Builder(this)
                .setTitle("标记地点")
                .setView(view)
                .setPositiveButton("保存", (dialog, which) -> {
                    Poi poi = new Poi();
                    poi.name = nameInput.getText().toString();
                    poi.lat = point.latitude;
                    poi.lng = point.longitude;
                    poi.province = address.getProvince();
                    poi.city = address.getCity();
                    poi.district = address.getDistrict();
                    poi.adcode = address.getAdCode();
                    poi.poiType = "";
                    poi.noElevator = noElevatorBox.isChecked();
                    savePoi(poi);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 点击地图标记点：弹出地名编辑弹窗，支持改名、勾选无电梯和删除。 */
    private void showEditPoiDialog(Poi poi) {
        View view = getLayoutInflater().inflate(R.layout.dialog_mark_poi, null);
        EditText nameInput = view.findViewById(R.id.mark_name_input);
        CheckBox noElevatorBox = view.findViewById(R.id.mark_no_elevator);
        TextView infoText = view.findViewById(R.id.mark_info_text);
        TextView copyAddr = view.findViewById(R.id.mark_copy_addr);
        nameInput.setText(poi.name);
        nameInput.setSelection(nameInput.getText().length());
        noElevatorBox.setChecked(poi.noElevator);
        String region = poi.regionLabel();
        infoText.setText((region.isEmpty() ? "" : "区域：" + region + "\n")
                + "经纬度：" + String.format(Locale.CHINA, "%.6f, %.6f", poi.lat, poi.lng));
        copyAddr.setVisibility(View.GONE);

        new AlertDialog.Builder(this)
                .setTitle("编辑地点")
                .setView(view)
                .setPositiveButton("保存", (dialog, which) -> {
                    String newName = GeoMath.normalizeName(nameInput.getText().toString());
                    boolean newNoElevator = noElevatorBox.isChecked();
                    if (newName.isEmpty()) {
                        Toast.makeText(this, "地点名称不能为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (newName.equals(poi.name) && newNoElevator == poi.noElevator) {
                        return;
                    }
                    for (Poi p : cachedPois) {
                        if (p.id != poi.id && newName.equals(p.name)) {
                            Toast.makeText(this, "已存在同名地点：" + newName, Toast.LENGTH_LONG).show();
                            return;
                        }
                    }
                    String oldName = poi.name;
                    if (!db.updatePoi(poi.id, newName, newNoElevator)) {
                        Toast.makeText(this, "保存失败，名称可能已存在", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    syncRenamedPrefIfMatched(oldName, newName);
                    loadPois();
                    Marker updated = markerByPoiId.get(poi.id);
                    if (updated != null) {
                        updated.showInfoWindow();
                    }
                    Toast.makeText(this, "已更新：" + newName + (newNoElevator ? " [无电梯]" : ""),
                            Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("删除", (dialog, which) -> confirmDeletePoi(poi))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 若当前顺路偏好里选中的正好是刚改名的地点，同步刷新显示名称。 */
    private void syncRenamedPrefIfMatched(String oldName, String newName) {
        if (oldName == null || oldName.isEmpty()) return;
        android.content.SharedPreferences prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        android.content.SharedPreferences.Editor editor = prefs.edit();
        boolean changed = false;
        if (oldName.equals(prefs.getString(RoutePreferenceActivity.KEY_ROUTE_PICKUP_NAME, ""))) {
            editor.putString(RoutePreferenceActivity.KEY_ROUTE_PICKUP_NAME, newName);
            changed = true;
        }
        if (oldName.equals(prefs.getString(RoutePreferenceActivity.KEY_ROUTE_DELIVERY_NAME, ""))) {
            editor.putString(RoutePreferenceActivity.KEY_ROUTE_DELIVERY_NAME, newName);
            changed = true;
        }
        if (changed) {
            editor.apply();
            OrderMonitorService.routePrefsDirty = true;
        }
    }

    private void confirmDeletePoi(Poi poi) {
        new AlertDialog.Builder(this)
                .setTitle("删除标记")
                .setMessage("确定删除「" + poi.name + "」吗？删除后不可恢复。")
                .setPositiveButton("删除", (dialog, which) -> {
                    db.deletePoi(poi.id);
                    loadPois();
                    Toast.makeText(this, "已删除：" + poi.name, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 点击下面列表行：平滑定位到地图对应标记并弹出名称气泡。 */
    private void focusPoiOnMap(Poi poi) {
        if (aMap == null || poi == null) return;
        hideKeyboard();
        LatLng target = new LatLng(poi.lat, poi.lng);
        aMap.animateCamera(CameraUpdateFactory.newLatLngZoom(target, 17f));
        Marker marker = markerByPoiId.get(poi.id);
        if (marker != null) {
            marker.showInfoWindow();
        }
    }

    private Poi fromPoiItem(PoiItem item) {
        Poi poi = new Poi();
        poi.name = item.getTitle();
        LatLonPoint point = item.getLatLonPoint();
        if (point != null) {
            poi.lat = point.getLatitude();
            poi.lng = point.getLongitude();
        }
        poi.province = item.getProvinceName();
        poi.city = item.getCityName();
        poi.district = item.getAdName();
        poi.adcode = item.getAdCode();
        poi.poiType = item.getTypeDes();
        return poi;
    }

    /** 保存前先去重：同名或 50 米内都视为重复。 */
    private void savePoi(Poi poi) {
        poi.name = GeoMath.normalizeName(poi.name);
        if (poi.name.isEmpty()) {
            Toast.makeText(this, "地点名称不能为空", Toast.LENGTH_SHORT).show();
            return;
        }
        String duplicate = findDuplicate(poi);
        if (duplicate != null) {
            Toast.makeText(this, "已标记过：" + duplicate + "，未保存", Toast.LENGTH_LONG).show();
            return;
        }
        db.insertPoi(poi);
        loadPois();
        Toast.makeText(this, "已保存：" + poi.name, Toast.LENGTH_SHORT).show();
    }

    private String findDuplicate(Poi candidate) {
        for (Poi p : cachedPois) {
            if (p.name.equals(candidate.name)) {
                return p.name;
            }
            double distance = GeoMath.haversineMeters(
                    p.lat, p.lng, candidate.lat, candidate.lng);
            if (distance <= DUPLICATE_RADIUS_METERS) {
                return p.name + "（距" + Math.round(distance) + "米）";
            }
        }
        return null;
    }

    /** 刷新列表（正序排序+模糊过滤）、汇总文字与地图标记。 */
    private void loadPois() {
        cachedPois = db.allPois();
        Collections.sort(cachedPois, (a, b) -> {
            int cmp = poiCollator.compare(a.name, b.name);
            return cmp != 0 ? cmp : Long.compare(a.id, b.id);
        });

        String keyword = filterInput == null ? "" : filterInput.getText().toString().trim();
        String lowerKeyword = keyword.toLowerCase(Locale.ROOT);
        String normKeyword = GeoMath.normalizeName(keyword).toLowerCase(Locale.ROOT);
        List<Poi> shown = cachedPois;
        if (!keyword.isEmpty()) {
            shown = new ArrayList<>();
            for (Poi poi : cachedPois) {
                if (matchesFilter(poi, lowerKeyword, normKeyword)) {
                    shown.add(poi);
                }
            }
        }

        poiList.removeAllViews();
        for (Poi poi : shown) {
            View row = getLayoutInflater().inflate(R.layout.item_poi_row, poiList, false);
            TextView text = row.findViewById(R.id.poi_row_text);
            Button deleteBtn = row.findViewById(R.id.poi_row_delete);
            String label = poi.name
                    + (poi.noElevator ? "  [无电梯]" : "")
                    + "  " + poi.regionLabel() + "  "
                    + String.format(Locale.CHINA, "%.5f, %.5f", poi.lat, poi.lng);
            text.setText(label);
            row.setOnClickListener(v -> focusPoiOnMap(poi));
            deleteBtn.setOnClickListener(v -> confirmDeletePoi(poi));
            poiList.addView(row);
        }
        String summary = "已标记 " + cachedPois.size() + " 个地点（点击地图标记改名，点击列表定位）";
        if (!keyword.isEmpty()) {
            summary += "，当前显示 " + shown.size() + " 个";
        }
        summaryText.setText(summary);
        refreshMarkers();
    }

    /** 模糊匹配：名称（含归一化后的名称）或省市区包含关键字即命中。 */
    private boolean matchesFilter(Poi poi, String lowerKeyword, String normKeyword) {
        if (poi.name != null && poi.name.toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
            return true;
        }
        if (normKeyword.isEmpty()) return false;
        String normName = GeoMath.normalizeName(poi.name).toLowerCase(Locale.ROOT);
        if (normName.contains(normKeyword)) {
            return true;
        }
        String region = poi.regionLabel();
        return region != null && region.toLowerCase(Locale.ROOT).contains(lowerKeyword);
    }

    private void refreshMarkers() {
        if (aMap == null) return;
        aMap.clear();
        markerByPoiId.clear();
        for (Poi poi : cachedPois) {
            String snippet = poi.noElevator
                    ? "[无电梯] " + poi.regionLabel()
                    : poi.regionLabel();
            Marker marker = aMap.addMarker(new MarkerOptions()
                    .position(new LatLng(poi.lat, poi.lng))
                    .title(poi.name)
                    .snippet(snippet.trim()));
            if (marker != null) {
                marker.setObject(poi);
                markerByPoiId.put(poi.id, marker);
            }
        }
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
    }

    private static String regionText(RegeocodeAddress address) {
        StringBuilder sb = new StringBuilder();
        appendSafe(sb, address.getProvince());
        appendSafe(sb, address.getCity());
        appendSafe(sb, address.getDistrict());
        return sb.length() == 0 ? "" : sb.toString();
    }

    private static void appendSafe(StringBuilder sb, String value) {
        if (value != null && !value.isEmpty()) {
            if (sb.length() > 0) sb.append(" ");
            sb.append(value);
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    @Override
    public void onLocationChanged(AMapLocation location) {
        if (location == null) return;
        if (location.getErrorCode() != 0) {
            Toast.makeText(this, "定位失败：" + location.getErrorInfo(), Toast.LENGTH_SHORT).show();
            return;
        }
        LatLng current = new LatLng(location.getLatitude(), location.getLongitude());
        lastKnownLoc = current;
        lastKnownCity = location.getCity();
        aMap.animateCamera(CameraUpdateFactory.newLatLngZoom(current, 16f));
        String address = location.getAddress() == null ? "" : location.getAddress();
        if (!address.isEmpty()) {
            Toast.makeText(this, "已定位：" + address, Toast.LENGTH_SHORT).show();
        }
        if (locationClient != null) {
            locationClient.stopLocation();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mapView != null) mapView.onResume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mapView != null) mapView.onPause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (mapView != null) mapView.onDestroy();
        if (locationClient != null) {
            locationClient.stopLocation();
            locationClient.onDestroy();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (mapView != null) mapView.onSaveInstanceState(outState);
    }
}
