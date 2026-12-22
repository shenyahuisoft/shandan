package com.shaudan.app;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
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

import java.util.List;
import java.util.Locale;

/**
 * 地图选点页：给顺路偏好设置选择希望取货/送货地点。
 * 点选/长按地图或搜索选中地点，确认后把名称+经纬度返回调用页。
 */
public class PoiPickerActivity extends AppCompatActivity
        implements PoiSearch.OnPoiSearchListener,
        GeocodeSearch.OnGeocodeSearchListener,
        AMapLocationListener {

    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_LAT = "lat";
    public static final String EXTRA_LNG = "lng";
    public static final String EXTRA_ADDRESS = "address";

    private static final int REQ_LOCATION = 3001;

    private MapView mapView;
    private AMap aMap;
    private EditText searchInput;
    private EditText nameInput;
    private TextView infoText;
    private LinearLayout panel;
    private GeocodeSearch geocodeSearch;
    private AMapLocationClient locationClient;
    private LatLng selectedPoint;
    private String lastKnownCity;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        MapsInitializer.updatePrivacyShow(this, true, true);
        MapsInitializer.updatePrivacyAgree(this, true);
        setContentView(R.layout.activity_poi_picker);

        mapView = findViewById(R.id.poi_picker_map);
        mapView.onCreate(savedInstanceState);
        aMap = mapView.getMap();
        aMap.getUiSettings().setZoomControlsEnabled(true);
        aMap.setOnMapClickListener(latLng -> selectPoint(latLng));
        aMap.setOnMapLongClickListener(latLng -> selectPoint(latLng));

        searchInput = findViewById(R.id.poi_picker_search_input);
        nameInput = findViewById(R.id.poi_picker_name_input);
        infoText = findViewById(R.id.poi_picker_info);
        panel = findViewById(R.id.poi_picker_panel);
        findViewById(R.id.poi_picker_search_btn).setOnClickListener(v ->
                searchPoi(searchInput.getText().toString()));
        findViewById(R.id.poi_picker_relocate_btn).setOnClickListener(v -> locateToCurrent());
        findViewById(R.id.poi_picker_confirm).setOnClickListener(v -> confirm());

        try {
            geocodeSearch = new GeocodeSearch(this);
            geocodeSearch.setOnGeocodeSearchListener(this);
        } catch (AMapException e) {
            Toast.makeText(this, "反查服务初始化失败", Toast.LENGTH_SHORT).show();
        }
        Intent launch = getIntent();
        String initName = launch != null ? launch.getStringExtra(EXTRA_NAME) : null;
        double initLat = launch != null ? launch.getDoubleExtra(EXTRA_LAT, Double.NaN) : Double.NaN;
        double initLng = launch != null ? launch.getDoubleExtra(EXTRA_LNG, Double.NaN) : Double.NaN;
        if (!Double.isNaN(initLat) && !Double.isNaN(initLng)) {
            LatLng target = new LatLng(initLat, initLng);
            selectedPoint = target;
            aMap.clear();
            aMap.addMarker(new MarkerOptions().position(target)
                    .title(TextUtils.isEmpty(initName) ? "当前位置" : initName));
            aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(target, 16f));
            if (!TextUtils.isEmpty(initName)) {
                searchInput.setText(initName);
                nameInput.setText(initName);
            }
            infoText.setText(String.format(Locale.CHINA, "%.6f, %.6f", initLat, initLng));
            panel.setVisibility(View.VISIBLE);
        } else {
            if (!TextUtils.isEmpty(initName)) {
                searchInput.setText(initName);
                nameInput.setText(initName);
            }
            autoLocateOnOpen();
        }
    }

    private void selectPoint(LatLng latLng) {
        selectedPoint = latLng;
        regeocode(latLng);
    }

    private void regeocode(LatLng latLng) {
        RegeocodeQuery query = new RegeocodeQuery(
                new LatLonPoint(latLng.latitude, latLng.longitude),
                200, GeocodeSearch.AMAP);
        geocodeSearch.getFromLocationAsyn(query);
    }

    private void searchPoi(String keyword) {
        String queryText = keyword == null ? "" : keyword.trim();
        if (TextUtils.isEmpty(queryText)) {
            Toast.makeText(this, "请输入地点名称", Toast.LENGTH_SHORT).show();
            return;
        }
        hideKeyboard();
        try {
            PoiSearch.Query query = new PoiSearch.Query(queryText, "",
                    lastKnownCity == null ? "" : lastKnownCity);
            query.setPageSize(20);
            query.setPageNum(0);
            PoiSearch poiSearch = new PoiSearch(this, query);
            poiSearch.setOnPoiSearchListener(this);
            poiSearch.searchPOIAsyn();
        } catch (AMapException e) {
            Toast.makeText(this, "搜索初始化失败：" + e.getErrorMessage(), Toast.LENGTH_SHORT).show();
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
                title.setText(item.getTitle());
                addr.setText(buildAddressLine(item));
                return row;
            }
        };
        list.setAdapter(adapter);
        int rows = Math.min(items.size(), 6);
        list.getLayoutParams().height = dp(rows * 80);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(view)
                .setNegativeButton("取消", null)
                .create();
        list.setOnItemClickListener((parent, v, pos, id) -> {
            PoiItem item = items.get(pos);
            LatLonPoint point = item.getLatLonPoint();
            if (point != null) {
                LatLng latLng = new LatLng(point.getLatitude(), point.getLongitude());
                selectedPoint = latLng;
                nameInput.setText(item.getTitle());
                infoText.setText(buildAddressLine(item));
                panel.setVisibility(View.VISIBLE);
                moveMarker(latLng);
                aMap.animateCamera(CameraUpdateFactory.newLatLngZoom(latLng, 16f));
            }
            dialog.dismiss();
        });
        dialog.show();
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
        if (selectedPoint == null) return;
        RegeocodeAddress address = result.getRegeocodeAddress();
        nameInput.setText(shortNameHint(address));
        infoText.setText("详细地址：" + safe(address.getFormatAddress())
                + (char) 10 + "经纬度：" + String.format(Locale.CHINA, "%.6f, %.6f",
                selectedPoint.latitude, selectedPoint.longitude));
        panel.setVisibility(View.VISIBLE);
        moveMarker(selectedPoint);
    }

    private void moveMarker(LatLng latLng) {
        if (aMap == null) return;
        aMap.clear();
        aMap.addMarker(new MarkerOptions().position(latLng).title(nameInput.getText().toString()));
    }

    private String shortNameHint(RegeocodeAddress address) {
        if (address.getPois() != null && !address.getPois().isEmpty()) {
            String poiTitle = safe(address.getPois().get(0).getTitle());
            if (!poiTitle.isEmpty()) return poiTitle;
        }
        String neighborhood = safe(address.getNeighborhood());
        if (!neighborhood.isEmpty()) return stripRegionPrefix(neighborhood, address);
        String building = safe(address.getBuilding());
        if (!building.isEmpty()) return stripRegionPrefix(building, address);
        return stripRegionPrefix(safe(address.getFormatAddress()), address);
    }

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

    private void confirm() {
        if (selectedPoint == null) {
            Toast.makeText(this, "请先在地图上点选位置或搜索选择", Toast.LENGTH_SHORT).show();
            return;
        }
        String name = nameInput.getText().toString().trim();
        if (TextUtils.isEmpty(name)) {
            Toast.makeText(this, "地点名称不能为空", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent();
        intent.putExtra(EXTRA_NAME, name);
        intent.putExtra(EXTRA_LAT, selectedPoint.latitude);
        intent.putExtra(EXTRA_LNG, selectedPoint.longitude);
        intent.putExtra(EXTRA_ADDRESS, infoText.getText().toString());
        setResult(RESULT_OK, intent);
        finish();
    }

    /** 页面打开时自动定位到当前位置。 */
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
            Toast.makeText(this, "正在定位", Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, "未授予定位权限，可手动拖动地图选点", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onLocationChanged(AMapLocation location) {
        if (location == null) return;
        if (location.getErrorCode() != 0) {
            Toast.makeText(this, "定位失败：" + location.getErrorInfo(), Toast.LENGTH_SHORT).show();
            return;
        }
        lastKnownCity = location.getCity();
        aMap.animateCamera(CameraUpdateFactory.newLatLngZoom(
                new LatLng(location.getLatitude(), location.getLongitude()), 16f));
        if (locationClient != null) {
            locationClient.stopLocation();
        }
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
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