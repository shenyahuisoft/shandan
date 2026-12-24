package com.shaudan.app;

import java.util.ArrayList;
import java.util.List;

/**
 * 顺路判定引擎：两条线路对比。
 *
 * 线路1：取货1 → 送货1（基准单，通常是已抢订单）
 * 线路2：取货2 → 送货2（候选单，通常是待抢订单）
 *
 * 三个条件全部满足才算顺路：
 * 1) 取货距离：取货1 与 取货2 ≤ 取货上限（默认 1km）
 * 2) 送货距离：送货1 与 送货2 ≤ 送货上限（默认 2km）
 * 3) 夹角：两条线路（取货→送货）的夹角 < 上限（默认 30 度）
 */
final class RouteMatcher {

    /** 线路短于该长度（米）时定位误差会让夹角失真，此时不做夹角判定。 */
    static final double MIN_ANGLE_SEGMENT_METERS = 300;
    /** 本地标记点参与匹配的最短名称长度，防止“大厦”等通用词误命中。 */
    static final int MIN_MARK_NAME_LENGTH = 3;
    /** 语音播报按坐标附近匹配已登记顺路小区的最大半径（米）。 */
    static final double SPEECH_NEARBY_POI_METERS = 150.0;

    /** 经纬度点。 */
    static class GeoPoint {
        final double lat;
        final double lng;

        GeoPoint(double lat, double lng) {
            this.lat = lat;
            this.lng = lng;
        }
    }

    /** 一条订单线路。 */
    static class Route {
        final GeoPoint pickup;
        final GeoPoint delivery;

        Route(GeoPoint pickup, GeoPoint delivery) {
            this.pickup = pickup;
            this.delivery = delivery;
        }
    }

    /** 对比结果。 */
    static class CompareResult {
        final double pickupMeters;
        final double deliveryMeters;
        /** 两条线路夹角（度）；任一段太短无法计算时为 -1。 */
        final double angleDegrees;
        /** 矩形走廊模式下，送货点到参考线路的横向偏离距离（米）；未计算时为 -1。 */
        final double lateralMeters;
        final boolean pickupOk;
        final boolean deliveryOk;
        final boolean angleOk;
        final boolean matched;

        CompareResult(double pickupMeters, double deliveryMeters, double angleDegrees,
                      boolean pickupOk, boolean deliveryOk, boolean angleOk) {
            this(pickupMeters, deliveryMeters, angleDegrees, -1, pickupOk, deliveryOk, angleOk);
        }

        CompareResult(double pickupMeters, double deliveryMeters, double angleDegrees,
                      double lateralMeters, boolean pickupOk, boolean deliveryOk, boolean angleOk) {
            this.pickupMeters = pickupMeters;
            this.deliveryMeters = deliveryMeters;
            this.angleDegrees = angleDegrees;
            this.lateralMeters = lateralMeters;
            this.pickupOk = pickupOk;
            this.deliveryOk = deliveryOk;
            this.angleOk = angleOk;
            this.matched = pickupOk && deliveryOk && angleOk;
        }
    }

    /** 从地址文字里找命中的标记点（双向包含，取最长命中名），没有返回 null。 */
    static Poi findMarkedPoi(List<Poi> pois, String addressText) {
        String addr = normalizeForPoiMatch(addressText);
        if (addr.isEmpty() || pois == null) return null;
        Poi best = null;
        int bestLen = 0;
        for (Poi poi : pois) {
            if (poi == null || poi.name == null) continue;
            String name = normalizeForPoiMatch(poi.name);
            if (name.isEmpty()) continue;
            boolean hit;
            if (addr.contains(name)) {
                // 订单地址包含标记名：名称太短（如“大厦”“花苑”）容易误命中，至少 3 个字。
                hit = name.length() >= MIN_MARK_NAME_LENGTH;
            } else if (name.contains(addr)) {
                // 标记名包含订单地址：地址片段须足够长且占标记名一半以上，避免短词误命中。
                hit = addr.length() >= MIN_MARK_NAME_LENGTH
                        && addr.length() * 2 >= name.length();
            } else {
                hit = false;
            }
            if (hit && name.length() > bestLen) {
                best = poi;
                bestLen = name.length();
            }
        }
        return best;
    }

    /**
     * 为顺路语音播报匹配「顺路地点管理」里已登记的小区/建筑名字：
     * 1) 优先按文字匹配最长登记名（严格返回登记名原文）；
     * 2) 文字未命中时，按送货坐标匹配 150 米内最近的已登记小区名。
     */
    static String findCommunityPoiForSpeech(List<Poi> pois, String addressText, GeoPoint deliveryPoint) {
        if (pois == null || pois.isEmpty()) return "";
        List<Poi> communityPois = new ArrayList<>();
        for (Poi poi : pois) {
            if (isSpeakableCommunityPoi(poi)) {
                communityPois.add(poi);
            }
        }
        if (communityPois.isEmpty()) return "";
        Poi byText = findMarkedPoi(communityPois, addressText);
        if (byText != null && byText.name != null) {
            return byText.name.trim();
        }
        if (deliveryPoint != null && !Double.isNaN(deliveryPoint.lat) && !Double.isNaN(deliveryPoint.lng)) {
            Poi nearest = null;
            double bestDist = SPEECH_NEARBY_POI_METERS;
            for (Poi poi : communityPois) {
                if (Double.isNaN(poi.lat) || Double.isNaN(poi.lng)) continue;
                double d = GeoMath.haversineMeters(deliveryPoint.lat, deliveryPoint.lng, poi.lat, poi.lng);
                if (d <= bestDist) {
                    bestDist = d;
                    nearest = poi;
                }
            }
            if (nearest != null && nearest.name != null) {
                return nearest.name.trim();
            }
        }
        return "";
    }

    /**
     * 为送货地址匹配地点库里的登记点（先文字包含匹配，再按送货坐标 150 米内匹配），
     * 用于判定小区“无电梯”等属性；未匹配到返回 null。
     */
    static Poi findMatchedPoiForDelivery(List<Poi> pois, String addressText, GeoPoint deliveryPoint) {
        if (pois == null || pois.isEmpty()) return null;
        Poi byText = findMarkedPoi(pois, addressText);
        if (byText != null) return byText;
        if (deliveryPoint != null && !Double.isNaN(deliveryPoint.lat) && !Double.isNaN(deliveryPoint.lng)) {
            Poi nearest = null;
            double bestDist = SPEECH_NEARBY_POI_METERS;
            for (Poi poi : pois) {
                if (poi == null || Double.isNaN(poi.lat) || Double.isNaN(poi.lng)) continue;
                double d = GeoMath.haversineMeters(deliveryPoint.lat, deliveryPoint.lng, poi.lat, poi.lng);
                if (d <= bestDist) {
                    bestDist = d;
                    nearest = poi;
                }
            }
            return nearest;
        }
        return null;
    }

    /** 过滤掉地点库中登记的餐饮/零售门店和纯路弄门牌，避免把商户或路号当小区名播报。 */
    private static boolean isSpeakableCommunityPoi(Poi poi) {
        if (poi == null || poi.name == null) return false;
        String name = poi.name.trim();
        if (name.length() < 2) return false;
        String type = poi.poiType == null ? "" : poi.poiType;
        if (type.contains("餐饮") || type.contains("购物") || type.contains("生活服务")) {
            return false;
        }
        if (AudioAlertPlayer.isMerchantOrPureRoadName(name)) {
            return false;
        }
        return true;
    }

    /** 匹配归一化：在去空白/全半角归一基础上，将“一期~十期”统一为“1期~10期”，消除登记名与订单写法差异。 */
    static String normalizeForPoiMatch(String raw) {
        String s = GeoMath.normalizeName(raw);
        if (s.isEmpty() || !s.contains("期")) return s;
        String[] cn = {"十期", "一十一期", "一期", "二期", "三期", "四期", "五期", "六期", "七期", "八期", "九期"};
        String[] num = {"10期", "11期", "1期", "2期", "3期", "4期", "5期", "6期", "7期", "8期", "9期"};
        for (int i = 0; i < cn.length; i++) {
            s = s.replace(cn[i], num[i]);
        }
        return s;
    }

    /** 对比两条线路是否顺路。 */
    static CompareResult compare(Route route1, Route route2,
                                 double pickupLimitMeters, double deliveryLimitMeters,
                                 double angleLimitDegrees) {
        double pickupMeters = GeoMath.haversineMeters(
                route1.pickup.lat, route1.pickup.lng,
                route2.pickup.lat, route2.pickup.lng);
        double deliveryMeters = GeoMath.haversineMeters(
                route1.delivery.lat, route1.delivery.lng,
                route2.delivery.lat, route2.delivery.lng);
        double angle = angleBetween(route1, route2);
        boolean pickupOk = pickupMeters <= pickupLimitMeters;
        boolean deliveryOk = deliveryMeters <= deliveryLimitMeters;
        boolean angleOk = angle < 0 || angle < angleLimitDegrees;
        return new CompareResult(pickupMeters, deliveryMeters, angle,
                pickupOk, deliveryOk, angleOk);
    }

    /**
     * 矩形走廊顺路判定：
     * 以参考线路 A(取货/当前位置) → B(希望送货) 为中线，向左右各延伸 corridorHalfWidthMeters 形成矩形走廊。
     * 订单取货点在 pickupLimitMeters 内，且送货点落在走廊内（不反方向、不远超终点、横向偏离 ≤ W）即算顺路。
     */
    static CompareResult compareCorridor(Route refRoute, Route orderRoute,
                                         double pickupLimitMeters,
                                         double corridorHalfWidthMeters,
                                         double deliveryLimitMeters) {
        double pickupMeters = GeoMath.haversineMeters(
                refRoute.pickup.lat, refRoute.pickup.lng,
                orderRoute.pickup.lat, orderRoute.pickup.lng);
        double deliveryMeters = GeoMath.haversineMeters(
                refRoute.delivery.lat, refRoute.delivery.lng,
                orderRoute.delivery.lat, orderRoute.delivery.lng);
        double angle = angleBetween(refRoute, orderRoute);
        boolean pickupOk = pickupMeters <= pickupLimitMeters;

        double midLat = Math.toRadians((refRoute.pickup.lat + refRoute.delivery.lat) / 2);
        double[] vRef = toMetersVector(refRoute.pickup, refRoute.delivery, midLat);
        double refLen = Math.hypot(vRef[0], vRef[1]);
        double lateralMeters;
        boolean corridorOk;
        if (refLen < MIN_ANGLE_SEGMENT_METERS) {
            // 已快到终点（<300m），退化为以终点为圆心
            lateralMeters = deliveryMeters;
            corridorOk = deliveryMeters <= Math.max(corridorHalfWidthMeters, deliveryLimitMeters);
        } else {
            double ux = vRef[0] / refLen;
            double uy = vRef[1] / refLen;
            double[] vD = toMetersVector(refRoute.pickup, orderRoute.delivery, midLat);
            double along = vD[0] * ux + vD[1] * uy;
            lateralMeters = Math.abs(vD[0] * uy - vD[1] * ux);
            boolean forwardOk = along >= -200 && along <= refLen + corridorHalfWidthMeters;
            boolean lateralOk = lateralMeters <= corridorHalfWidthMeters;
            corridorOk = forwardOk && lateralOk;
        }
        return new CompareResult(pickupMeters, deliveryMeters, angle, lateralMeters,
                pickupOk, corridorOk, true);
    }

    /** 两条线路的夹角（度）；任一段太短无法计算时返回 -1。 */
    static double angleBetween(Route route1, Route route2) {
        double midLat = Math.toRadians((route1.pickup.lat + route2.pickup.lat) / 2);
        double[] v1 = toMetersVector(route1.pickup, route1.delivery, midLat);
        double[] v2 = toMetersVector(route2.pickup, route2.delivery, midLat);
        double n1 = Math.hypot(v1[0], v1[1]);
        double n2 = Math.hypot(v2[0], v2[1]);
        if (n1 < MIN_ANGLE_SEGMENT_METERS || n2 < MIN_ANGLE_SEGMENT_METERS) return -1;
        double dot = v1[0] * v2[0] + v1[1] * v2[1];
        double cos = dot / (n1 * n2);
        cos = Math.max(-1.0, Math.min(1.0, cos));
        return Math.toDegrees(Math.acos(cos));
    }

    /**
     * 计算 point 相对于起点 from 沿参考方向 (from -> target) 的前进投影距离（米）。
     * 返回 <= 0 表示 point 还在 from 的身后（反方向）或原地未前进；目标距离过短时返回 Double.NaN。
     */
    static double forwardProjectionMeters(GeoPoint from, GeoPoint target, GeoPoint point) {
        double midLat = Math.toRadians((from.lat + target.lat) / 2);
        double[] ref = toMetersVector(from, target, midLat);
        double refLen = Math.hypot(ref[0], ref[1]);
        if (refLen < 1.0) return Double.NaN;
        double[] vec = toMetersVector(from, point, midLat);
        return (vec[0] * ref[0] + vec[1] * ref[1]) / refLen;
    }

    /** 经纬度差换算成以中纬度为基准的近似平面米向量（东 x、北 y）。 */
    private static double[] toMetersVector(GeoPoint from, GeoPoint to, double midLatRad) {
        double northMeters = (to.lat - from.lat) * 110574.0;
        double eastMeters = (to.lng - from.lng) * 111320.0 * Math.cos(midLatRad);
        return new double[]{eastMeters, northMeters};
    }
}
