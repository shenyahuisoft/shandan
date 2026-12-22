package com.shaudan.app;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import com.amap.api.maps.MapsInitializer;
import com.amap.api.services.core.AMapException;
import com.amap.api.services.core.LatLonPoint;
import com.amap.api.services.core.PoiItem;
import com.amap.api.services.geocoder.GeocodeAddress;
import com.amap.api.services.geocoder.GeocodeQuery;
import com.amap.api.services.geocoder.GeocodeSearch;
import com.amap.api.services.poisearch.PoiResult;
import com.amap.api.services.poisearch.PoiSearch;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 地址→坐标解析器：本地标记点 → 高德 POI 搜索 → 高德地理编码兜底。
 *
 * 订单地址串混有噪音（脱敏室号、"商户已出货"、"( )送达"、重复门牌等），
 * 直接整串搜 POI 会命中无关地点（如"伸大厦"）。因此搜索前先清洗并去掉重复门牌，
 * 搜索结果再做"工作区域"合理性校验，偏离标记点聚集区的结果一律丢弃。
 */
final class RouteGeocoder {

    private static final String TAG = "ShaudanGeo";
    /** 结果超出工作区域中心这么远就判为不可信（米）。标记点库跨度约10km，取两倍余量。 */
    private static final double MAX_PLAUSIBLE_METERS = 20_000;
    /** 地名片段：连续汉字 + 数字 + 号/弄/幢/层（如"孙桥花苑35号"、"益江路511弄"）。 */
    private static final Pattern PLACE_TOKEN = Pattern.compile("[\\u4e00-\\u9fa5]+\\d+(?:号|弄|幢|层)");
    /** 提取文本中明确的“（区/镇）+ 路名 + 弄/号”门牌片段，用于校验店铺分店是否跨区错配。 */
    private static final Pattern EXPLICIT_ROAD_ADDR = Pattern.compile(
            "([\\u4e00-\\u9fa5]{2,10}(?:大道|公路|路|街))\\s*(\\d+\\s*[弄号](?:\\s*\\d+\\s*号)?)");
    private static final Pattern REGION_PREFIX_IN_ROAD = Pattern.compile(
            "^.*?(?:自由贸易试验区|市|新区|区|镇|街道)");

    private final Context appContext;
    private GeocodeSearch geocodeSearch;
    private String region = "";
    private String district = "";
    /** POI 搜索用的城市名（高德 Query 要城市名，不是区县 adcode）。 */
    private String queryCity = "上海";
    /** 工作区域中心（由标记点库均值算出），用于校验搜索结果是否离谱。 */
    private double centerLat = Double.NaN;
    private double centerLng = Double.NaN;
    private int lastPoiVersion = -1;
    /** 地址→坐标的内存缓存（仅缓存成功结果，标记库变更时清空），避免每轮扫描重复请求高德。 */
    private static final int CACHE_MAX = 200;
    private final java.util.Map<String, RouteMatcher.GeoPoint> resolvedCache =
            new java.util.LinkedHashMap<String, RouteMatcher.GeoPoint>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, RouteMatcher.GeoPoint> eldest) {
                    return size() > CACHE_MAX;
                }
            };

    RouteGeocoder(Context context) {
        appContext = context.getApplicationContext();
        refreshRegion();
    }

    /** 刷新反查区域与工作区中心（按版本缓存，仅在标记点库变更时重算）。 */
    void refreshRegion() {
        PoiDb db = PoiDb.get(appContext);
        int currentVersion = db.getVersion();
        if (currentVersion == lastPoiVersion) {
            return;
        }
        lastPoiVersion = currentVersion;
        synchronized (resolvedCache) {
            resolvedCache.clear();
        }
        List<Poi> pois = db.allPois();
        region = "";
        district = "";
        queryCity = "";
        centerLat = Double.NaN;
        centerLng = Double.NaN;
        double latSum = 0;
        double lngSum = 0;
        int pointCount = 0;
        for (Poi poi : pois) {
            if (region.isEmpty() && poi.adcode != null && !poi.adcode.isEmpty()) {
                region = poi.adcode;
            }
            if (district.isEmpty() && poi.district != null && !poi.district.isEmpty()) {
                district = poi.district;
            }
            if (queryCity.isEmpty() && poi.city != null && !poi.city.isEmpty()) {
                queryCity = poi.city.endsWith("市")
                        ? poi.city.substring(0, poi.city.length() - 1) : poi.city;
            }
            if (!Double.isNaN(poi.lat) && !Double.isNaN(poi.lng)) {
                latSum += poi.lat;
                lngSum += poi.lng;
                pointCount++;
            }
            if (!region.isEmpty() && !district.isEmpty() && !queryCity.isEmpty() && pointCount > 0) break;
        }
        if (pointCount > 0) {
            centerLat = latSum / pointCount;
            centerLng = lngSum / pointCount;
        }
        if (queryCity.isEmpty()) queryCity = "上海";
        if (region.isEmpty()) {
            for (Poi poi : pois) {
                if (poi.city != null && !poi.city.isEmpty()) {
                    region = poi.city;
                    break;
                }
            }
        }
    }

    /** 解析地址：标记点 → POI 店铺搜索 → 地理编码；失败返回 null。 */
    RouteMatcher.GeoPoint resolve(String address) {
        if (TextUtils.isEmpty(address)) return null;
        synchronized (resolvedCache) {
            RouteMatcher.GeoPoint cached = resolvedCache.get(address);
            if (cached != null) return cached;
        }
        RouteMatcher.GeoPoint point = resolveUncached(address);
        if (point != null) {
            synchronized (resolvedCache) {
                resolvedCache.put(address, point);
            }
        }
        return point;
    }

    private RouteMatcher.GeoPoint resolveUncached(String address) {
        RouteMatcher.GeoPoint point = resolveOnce(address);
        if (point != null) return point;

        String strippedLong = OrderParser.stripLongNoteParentheticals(address);
        if (!strippedLong.isEmpty() && !strippedLong.equals(address)) {
            point = resolveOnce(strippedLong);
            if (point != null) return point;
        }

        String strippedAll = address.replaceAll("[（(][^）()]*[）)]", " ")
                .replaceAll("\\s+", " ").trim();
        if (!strippedAll.isEmpty() && !strippedAll.equals(address) && !strippedAll.equals(strippedLong)) {
            return resolveOnce(strippedAll);
        }
        return null;
    }

    private RouteMatcher.GeoPoint resolveOnce(String address) {
        Poi poi = RouteMatcher.findMarkedPoi(PoiDb.get(appContext).allPois(), address);
        if (poi != null) {
            Log.d(TAG, "命中本地标记: " + address + " -> " + poi.name);
            return new RouteMatcher.GeoPoint(poi.lat, poi.lng);
        }
        RouteMatcher.GeoPoint point = searchPoi(address);
        if (point != null) return point;
        return geocode(address);
    }

    /** 店名转搜索词：括号/标点改成空格，保留品牌名和分店名。 */
    private static String poiQuery(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("[!！?？()（）\\[\\]【】{},，.。/\\\\|]+", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    /**
     * 清洗订单地址串，提取适合 POI 搜索的有效地名。
     * 订单地址典型噪音：脱敏"***室"、重复门牌、"商户已出货"、"( )送达"、楼层房号等。
     * 例："张江镇孙桥花苑35号孙桥路306号孙桥花苑35号4层***室 商户已出货 ( )送达"
     *     → "张江镇孙桥花苑35号孙桥路306号"
     */
    private static String cleanOrderAddress(String raw) {
        if (raw == null) return "";
        String s = raw;
        // 0) 去掉容易把高德带偏到外高桥保税区的“中国(上海)自由贸易试验区”工商注册前缀
        s = s.replaceAll("中国\\s*[（(]?\\s*上海\\s*[）)]?\\s*自由贸易试验区", " ");
        // 1) 去掉空括号与脱敏室号/楼层房号噪音
        s = s.replaceAll("[（(]\\s*[)）]", " ");
        s = s.replaceAll("\\d+层\\*{2,}\\d*室?", " ");
        s = s.replaceAll("\\d+幢\\d*单元?\\d*层?\\*{2,}\\d*室?", " ");
        s = s.replaceAll("\\*{2,}\\d*室?", " ");
        s = OrderParser.stripCardStatusTags(s);
        // 2) 去掉重复门牌（如"孙桥花苑35号"出现两次，只留第一次）
        s = dedupePlaceTokens(s);
        // 3) 标点归一、折叠空白
        return poiQuery(s).trim();
    }

    /** 门牌数字（如"35号"里的35），用于识别重复门牌。 */
    private static final Pattern HOUSE_NUMBER = Pattern.compile("\\d+(?=号|弄)");

    /** 去掉重复的门牌片段（按门牌数字判重，如"孙桥花苑35号"出现两次只留第一次）。 */
    private static String dedupePlaceTokens(String s) {
        Matcher m = PLACE_TOKEN.matcher(s);
        List<String> seenNumbers = new ArrayList<>();
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String token = m.group();
            Matcher num = HOUSE_NUMBER.matcher(token);
            String key = num.find() ? num.group() : token;
            if (seenNumbers.contains(key)) {
                m.appendReplacement(sb, " ");
            } else {
                seenNumbers.add(key);
                m.appendReplacement(sb, Matcher.quoteReplacement(token));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 搜索结果是否落在工作区域内：无可信中心时不校验，避免误拒绝。 */
    private boolean isPlausible(RouteMatcher.GeoPoint point) {
        if (point == null || Double.isNaN(centerLat) || Double.isNaN(centerLng)) return true;
        double meters = GeoMath.haversineMeters(centerLat, centerLng, point.lat, point.lng);
        boolean ok = meters <= MAX_PLAUSIBLE_METERS;
        Log.d(TAG, "区域校验: (" + point.lat + "," + point.lng + ") 距中心 "
                + Math.round(meters) + "m " + (ok ? "通过" : "丢弃"));
        return ok;
    }

    /**
     * 用高德 POI 搜索解析地址。
     * 若地址中带有明确的“XX路XX弄/号”门牌，强制校验返回 POI 的路段一致性；
     * 若高德未收录该小店而返回了外区同名连锁分店（如张江店搜到江宁路店），自动改用纯道路门牌精准定位。
     */
    private RouteMatcher.GeoPoint searchPoi(String address) {
        String queryText = cleanOrderAddress(address);
        if (queryText.isEmpty()) return null;
        String[] roadInfo = extractExplicitRoad(queryText);
        String expectedRoad = roadInfo != null ? roadInfo[0] : "";
        String roadOnlyQuery = roadInfo != null ? roadInfo[1] : "";
        RouteMatcher.GeoPoint hit = runPoiQuery(address, queryText, expectedRoad);
        if (hit != null) return hit;
        if (!roadOnlyQuery.isEmpty() && !roadOnlyQuery.equals(queryText)) {
            Log.d(TAG, "店名未命中同路段POI，改用道路门牌定位: " + roadOnlyQuery + " (路段:" + expectedRoad + ")");
            hit = runPoiQuery(address, roadOnlyQuery, expectedRoad);
            if (hit != null) return hit;
            RouteMatcher.GeoPoint geoHit = geocode(roadOnlyQuery);
            if (geoHit != null) return geoHit;
        }
        return null;
    }

    private RouteMatcher.GeoPoint runPoiQuery(String rawAddress, String queryText, String expectedRoad) {
        try {
            MapsInitializer.updatePrivacyShow(appContext, true, true);
            MapsInitializer.updatePrivacyAgree(appContext, true);
            String city = queryCity.isEmpty() ? "上海" : queryCity;
            PoiSearch.Query query = new PoiSearch.Query(queryText, "", city);
            query.setPageSize(20);
            query.setPageNum(0);
            PoiSearch search = new PoiSearch(appContext, query);
            PoiResult result = search.searchPOI();
            List<PoiItem> items = result == null ? null : result.getPois();
            if (items != null && !items.isEmpty()) {
                for (PoiItem item : items) {
                    if (item == null || item.getLatLonPoint() == null) continue;
                    if (!expectedRoad.isEmpty() && !poiMatchesRoad(item, expectedRoad)) {
                        Log.d(TAG, "丢弃跨路段同名分店: " + item.getTitle() + " [" + item.getSnippet()
                                + "] (期望路段:" + expectedRoad + ")");
                        continue;
                    }
                    LatLonPoint point = item.getLatLonPoint();
                    RouteMatcher.GeoPoint candidate = new RouteMatcher.GeoPoint(
                            point.getLatitude(), point.getLongitude());
                    if (isPlausible(candidate)) {
                        Log.d(TAG, "POI搜索: " + rawAddress + " [词:" + queryText + "] -> "
                                + item.getTitle() + " (" + point.getLatitude() + ","
                                + point.getLongitude() + ")");
                        return candidate;
                    }
                    Log.d(TAG, "POI结果超出工作区，丢弃: " + item.getTitle());
                }
            }
            Log.d(TAG, "POI搜索无可信结果: " + rawAddress + " [词:" + queryText + "]");
        } catch (AMapException e) {
            Log.d(TAG, "POI搜索失败: " + rawAddress + " " + e.getErrorMessage());
        } catch (Exception e) {
            Log.d(TAG, "POI搜索异常: " + rawAddress + " " + e);
        }
        return null;
    }

    /** 提取 {纯路名(如"益江路"), 镇+路+门牌查询词(如"张江镇益江路135弄46号")}；无明确道路门牌时返回 null。 */
    private static String[] extractExplicitRoad(String cleaned) {
        if (cleaned == null || cleaned.isEmpty()) return null;
        Matcher m = EXPLICIT_ROAD_ADDR.matcher(cleaned);
        if (!m.find()) return null;
        String prefixAndRoad = m.group(1);
        String numberPart = m.group(2).replaceAll("\\s+", "");
        String pureRoad = REGION_PREFIX_IN_ROAD.matcher(prefixAndRoad).replaceFirst("").trim();
        // 若路名前还粘着小区字（如“川杨新苑二期顺和路”），从常见小区后缀之后切出纯路名
        pureRoad = pureRoad.replaceFirst("^.*?(?:[0-9一二三四五六七八九十]+期|[东南西北中]区|小区|花苑|花园|家园|新苑|新村|公寓|大厦|广场|中心|[苑园城府庭居里湾庄村宅])", "").trim();
        if (pureRoad.length() < 2) return null;
        String fullQuery = (prefixAndRoad + numberPart).replaceAll("\\s+", "");
        return new String[]{pureRoad, fullQuery};
    }

    private static boolean poiMatchesRoad(PoiItem item, String expectedRoad) {
        String title = item.getTitle() == null ? "" : item.getTitle();
        String snippet = item.getSnippet() == null ? "" : item.getSnippet();
        return title.contains(expectedRoad) || snippet.contains(expectedRoad);
    }

    /** 高德地理编码兜底，返回第一个落在工作区内的结果；失败返回 null。 */
    RouteMatcher.GeoPoint geocode(String address) {
        if (TextUtils.isEmpty(address)) return null;
        try {
            if (geocodeSearch == null) {
                MapsInitializer.updatePrivacyShow(appContext, true, true);
                MapsInitializer.updatePrivacyAgree(appContext, true);
                geocodeSearch = new GeocodeSearch(appContext);
            }
            String queryText = cleanOrderAddress(address);
            if (!district.isEmpty() && !queryText.contains(district)) {
                queryText = district + queryText;
            }
            List<GeocodeAddress> addresses = geocodeSearch.getFromLocationName(
                    new GeocodeQuery(queryText, region));
            if (addresses == null || addresses.isEmpty()) {
                Log.d(TAG, "地理编码无结果: " + address);
                return null;
            }
            for (GeocodeAddress addressItem : addresses) {
                LatLonPoint point = addressItem.getLatLonPoint();
                if (point == null) continue;
                RouteMatcher.GeoPoint candidate = new RouteMatcher.GeoPoint(
                        point.getLatitude(), point.getLongitude());
                if (isPlausible(candidate)) {
                    Log.d(TAG, "地理编码: " + address + " -> "
                            + point.getLatitude() + "," + point.getLongitude());
                    return candidate;
                }
                Log.d(TAG, "地理编码结果超出工作区，丢弃");
            }
        } catch (AMapException e) {
            return null;
        } catch (Exception e) {
            return null;
        }
        return null;
    }
}
