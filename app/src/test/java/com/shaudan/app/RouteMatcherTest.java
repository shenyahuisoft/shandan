package com.shaudan.app;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RouteMatcherTest {

    // 基准线路：大致正北方向约 5km（31.2000,121.6000 -> 31.2450,121.6000）
    private static final RouteMatcher.GeoPoint A = new RouteMatcher.GeoPoint(31.2000, 121.6000);
    private static final RouteMatcher.GeoPoint B = new RouteMatcher.GeoPoint(31.2450, 121.6000);
    private static final RouteMatcher.Route REF = new RouteMatcher.Route(A, B);

    @Test
    public void corridor_acceptsMidwayOrderWithinHalfWidth() {
        // 取货在 A 附近 200m，送货在中途偏东约 500m
        RouteMatcher.Route order = new RouteMatcher.Route(
                new RouteMatcher.GeoPoint(31.2010, 121.6010),
                new RouteMatcher.GeoPoint(31.2250, 121.6050));
        RouteMatcher.CompareResult res = RouteMatcher.compareCorridor(REF, order, 1000, 1000, 5000);
        assertTrue(res.matched);
        assertTrue(res.lateralMeters < 600);
    }

    @Test
    public void corridor_rejectsOrderOutsideHalfWidth() {
        // 送货偏东约 2.5km，超过 1000m 走廊半宽
        RouteMatcher.Route order = new RouteMatcher.Route(
                new RouteMatcher.GeoPoint(31.2010, 121.6010),
                new RouteMatcher.GeoPoint(31.2250, 121.6260));
        RouteMatcher.CompareResult res = RouteMatcher.compareCorridor(REF, order, 1000, 1000, 5000);
        assertFalse(res.matched);
        assertTrue(res.lateralMeters > 2000);
    }

    @Test
    public void corridor_rejectsBackwardOrder() {
        // 送货在 A 点南侧（反方向约 1km）
        RouteMatcher.Route order = new RouteMatcher.Route(
                new RouteMatcher.GeoPoint(31.2000, 121.6000),
                new RouteMatcher.GeoPoint(31.1900, 121.6000));
        RouteMatcher.CompareResult res = RouteMatcher.compareCorridor(REF, order, 1000, 1000, 5000);
        assertFalse(res.matched);
    }
}
