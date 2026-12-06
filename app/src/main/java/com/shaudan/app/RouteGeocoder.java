package com.shaudan.app;

import android.content.Context;
import android.text.TextUtils;

import com.amap.api.maps.MapsInitializer;
import com.amap.api.services.core.AMapException;
import com.amap.api.services.core.LatLonPoint;
import com.amap.api.services.geocoder.GeocodeAddress;
import com.amap.api.services.geocoder.GeocodeQuery;
import com.amap.api.services.geocoder.GeocodeSearch;

import java.util.List;

/**
 * 地址→坐标解析器：先匹配本地标记点，未命中再走高德反查。
 * 反查区域从标记点库自动推断（adcode 优先、城市兜底），区县名给短名称加前缀。
 * 同步反查只允许在后台线程调用。
 */
final class RouteGeocoder {

    private final Context appContext;
    private GeocodeSearch geocodeSearch;
    private String region = "";
    private String district = "";

    RouteGeocoder(Context context) {
        appContext = context.getApplicationContext();
        refreshRegion();
    }

    /** 刷新反查区域（每次从标记点库读取，保证新标记的小区立即可用）。 */
    void refreshRegion() {
        List<Poi> pois = PoiDb.get(appContext).allPois();
        region = "";
        district = "";
        for (Poi poi : pois) {
            if (region.isEmpty() && poi.adcode != null && !poi.adcode.isEmpty()) {
                region = poi.adcode;
            }
            if (district.isEmpty() && poi.district != null && !poi.district.isEmpty()) {
                district = poi.district;
            }
            if (!region.isEmpty() && !district.isEmpty()) break;
        }
        if (region.isEmpty()) {
            for (Poi poi : pois) {
                if (poi.city != null && !poi.city.isEmpty()) {
                    region = poi.city;
                    break;
                }
            }
        }
    }

    /** 解析地址：标记点命中优先，未命中走反查；失败返回 null。 */
    RouteMatcher.GeoPoint resolve(String address) {
        if (TextUtils.isEmpty(address)) return null;
        Poi poi = RouteMatcher.findMarkedPoi(PoiDb.get(appContext).allPois(), address);
        if (poi != null) return new RouteMatcher.GeoPoint(poi.lat, poi.lng);
        return geocode(address);
    }

    /** 高德反查地址，返回第一个结果的坐标；失败返回 null。 */
    RouteMatcher.GeoPoint geocode(String address) {
        if (TextUtils.isEmpty(address)) return null;
        try {
            if (geocodeSearch == null) {
                MapsInitializer.updatePrivacyShow(appContext, true, true);
                MapsInitializer.updatePrivacyAgree(appContext, true);
                geocodeSearch = new GeocodeSearch(appContext);
            }
            String queryText = district.isEmpty() || address.contains(district)
                    ? address : district + address;
            List<GeocodeAddress> addresses = geocodeSearch.getFromLocationName(
                    new GeocodeQuery(queryText, region));
            if (addresses == null || addresses.isEmpty()) {
                return null;
            }
            GeocodeAddress addressItem = addresses.get(0);
            LatLonPoint point = addressItem.getLatLonPoint();
            if (point == null) return null;
            return new RouteMatcher.GeoPoint(point.getLatitude(), point.getLongitude());
        } catch (AMapException e) {
            return null;
        } catch (Exception e) {
            return null;
        }
    }
}
