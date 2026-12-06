package com.shaudan.app;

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
        final boolean pickupOk;
        final boolean deliveryOk;
        final boolean angleOk;
        final boolean matched;

        CompareResult(double pickupMeters, double deliveryMeters, double angleDegrees,
                      boolean pickupOk, boolean deliveryOk, boolean angleOk) {
            this.pickupMeters = pickupMeters;
            this.deliveryMeters = deliveryMeters;
            this.angleDegrees = angleDegrees;
            this.pickupOk = pickupOk;
            this.deliveryOk = deliveryOk;
            this.angleOk = angleOk;
            this.matched = pickupOk && deliveryOk && angleOk;
        }
    }

    /** 从地址文字里找命中的标记点（双向包含，取最长命中名），没有返回 null。 */
    static Poi findMarkedPoi(List<Poi> pois, String addressText) {
        String addr = GeoMath.normalizeName(addressText);
        if (addr.isEmpty()) return null;
        Poi best = null;
        int bestLen = 0;
        for (Poi poi : pois) {
            String name = GeoMath.normalizeName(poi.name);
            if (name.isEmpty()) continue;
            if (addr.contains(name) || name.contains(addr)) {
                if (name.length() > bestLen) {
                    best = poi;
                    bestLen = name.length();
                }
            }
        }
        return best;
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

    /** 两条线路的夹角（度）；任一段太短无法计算时返回 -1。 */
    static double angleBetween(Route route1, Route route2) {
        double midLat = Math.toRadians((route1.pickup.lat + route2.pickup.lat) / 2);
        double[] v1 = toMetersVector(route1.pickup, route1.delivery, midLat);
        double[] v2 = toMetersVector(route2.pickup, route2.delivery, midLat);
        double n1 = Math.hypot(v1[0], v1[1]);
        double n2 = Math.hypot(v2[0], v2[1]);
        if (n1 < 1 || n2 < 1) return -1;
        double dot = v1[0] * v2[0] + v1[1] * v2[1];
        double cos = dot / (n1 * n2);
        cos = Math.max(-1.0, Math.min(1.0, cos));
        return Math.toDegrees(Math.acos(cos));
    }

    /** 经纬度差换算成以中纬度为基准的近似平面米向量（东 x、北 y）。 */
    private static double[] toMetersVector(GeoPoint from, GeoPoint to, double midLatRad) {
        double northMeters = (to.lat - from.lat) * 110574.0;
        double eastMeters = (to.lng - from.lng) * 111320.0 * Math.cos(midLatRad);
        return new double[]{eastMeters, northMeters};
    }
}
