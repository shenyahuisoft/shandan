package com.shaudan.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 订单过滤、顺路比对与去重评估器。
 * 供无障碍轮询（OrderMonitorService）与通知监听（OrderAlertService）共用，
 * 保证两条链路的距离门槛、高价豁免、顺路校验、高楼层标注与去重节流完全一致。
 */
final class OrderEvaluator {

    @FunctionalInterface
    interface PollLogger {
        void log(String state);
    }

    private static final String TAG = "Shaudan";
    private static final long MIN_ALERT_INTERVAL_MS = 3_000L;
    /** 地址达到这个楼层及以上时，在提醒中特别标注步梯高楼层。 */
    private static final int STAIR_FLOOR_ALERT = 6;
    private static final int MAX_RECENT_FINGERPRINTS = 10;
    /** 同一订单提醒后的去重有效期：10 分钟内不再重复提示。 */
    private static final long ALERT_DEDUP_WINDOW_MS = 10 * 60 * 1000L;
    private static final int MAX_ALERTED_FINGERPRINTS = 100;
    /** 地址解析失败后的重试冷却，避免每轮扫描都狂刷高德接口。 */
    private static final long ROUTE_RETRY_COOLDOWN_MS = 8_000L;
    private final java.util.Map<String, Long> routeRetryAt =
            new java.util.LinkedHashMap<String, Long>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Long> eldest) {
                    return size() > 50;
                }
            };

    private static volatile OrderEvaluator instance;

    static OrderEvaluator get(Context context) {
        if (instance == null) {
            synchronized (OrderEvaluator.class) {
                if (instance == null) {
                    instance = new OrderEvaluator(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private final Context appContext;
    private final java.util.Map<String, Long> recentOrderFingerprints =
            new java.util.LinkedHashMap<String, Long>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Long> eldest) {
                    return size() > MAX_ALERTED_FINGERPRINTS;
                }
            };
    private final List<String> recentRouteRejectedFingerprints = new ArrayList<>();
    private final Object lock = new Object();
    private volatile long lastAlertAt;
    private RouteGeocoder routeGeocoder;

    private OrderEvaluator(Context appContext) {
        this.appContext = appContext;
    }

    long getLastAlertAt() {
        return lastAlertAt;
    }

    void clearAlertedHistory() {
        synchronized (lock) {
            recentOrderFingerprints.clear();
        }
    }

    void clearRouteRejectedHistory() {
        synchronized (lock) {
            recentRouteRejectedFingerprints.clear();
            routeRetryAt.clear();
        }
    }

    /**
     * 评估单张订单卡片（或在通知文本中解析出的首单）。
     * 返回 true 表示本次实际触发了提醒。
     */
    boolean evaluateCard(String text, List<Integer> tops, List<OrderParser.ScreenTextSpan> spans,
                         int cardIndex, SharedPreferences prefs, String sourceLabel,
                         PollLogger pollLogger) {
        int[] card = OrderParser.parseCard(text, tops, cardIndex);
        if (card == null) return false;
        int floor = OrderParser.parseCardFloor(text, tops, spans, cardIndex);
        int priceCents = OrderParser.parseCardPrice(text, tops, cardIndex);
        String signature = OrderParser.cardFingerprint(text, tops, cardIndex);
        if (signature.isEmpty()) {
            signature = fallbackFingerprint(text);
        }
        String cardLabel = sourceLabel != null ? sourceLabel : "第" + (cardIndex + 1) + "单";
        logPoll(pollLogger, cardLabel + ": 取货" + card[0] + "米 送货" + card[1] + "米 价格" + priceCents + "分");
        if (hasRecentOrder(signature)) {
            Log.d(TAG, cardLabel + "已在近期提醒过，跳过重复提醒");
            return false;
        }
        boolean debugForceRoute = prefs.getBoolean(MainActivity.KEY_DEBUG_FORCE_ROUTE, false);
        if (debugForceRoute && cardIndex == 0) {
            Log.d(TAG, "【调试】强制顺路模式已开启，跳过距离门槛与顺路拦截");
        }
        boolean routePrefSet = !TextUtils.isEmpty(
                prefs.getString(RoutePreferenceActivity.KEY_ROUTE_DELIVERY_NAME, ""));
        boolean routeFiltered = debugForceRoute || routePrefSet;
        int pickupLimit = prefs.getInt(MainActivity.KEY_PICKUP_THRESHOLD, MainActivity.DEFAULT_PICKUP_THRESHOLD);
        int deliveryLimit = prefs.getInt(MainActivity.KEY_DELIVERY_THRESHOLD, MainActivity.DEFAULT_DELIVERY_THRESHOLD);
        int highPriceFen = prefs.getInt(MainActivity.KEY_HIGH_PRICE_THRESHOLD_FEN, MainActivity.DEFAULT_HIGH_PRICE_FEN);
        boolean highPrice = priceCents >= 0 && priceCents >= highPriceFen;
        // 接单条件（取货上限/送货上限）对所有单都生效，顺路单也不例外。
        // 只有调试「强制顺路」开关才会跳过距离门槛；高价单保留原有的取货距离豁免。
        if (!debugForceRoute) {
            boolean withinDelivery = card[1] <= deliveryLimit;
            if (!withinDelivery) {
                Log.d(TAG, cardLabel + "送货" + card[1] + "m 超过接单条件上限" + deliveryLimit + "m，跳过");
                return false;
            }
            boolean withinPickup = card[0] <= pickupLimit;
            if (!withinPickup && !highPrice) {
                Log.d(TAG, cardLabel + "取货" + card[0] + "m 超过接单条件上限" + pickupLimit
                        + "m 且非高价单，跳过");
                return false;
            }
        }
        String routeDetail = "";
        String routeDelivery = "";
        String routeSpokenCommunity = null;
        boolean routeNoElevator = false;
        if (routeFiltered) {
            if (hasRecentRouteRejected(signature)) {
                Log.d(TAG, cardLabel + "已被顺路过滤拦截过，跳过重复解析");
                return false;
            }
            Long retryAt;
            synchronized (lock) {
                retryAt = routeRetryAt.get(signature);
            }
            if (retryAt != null && System.currentTimeMillis() < retryAt) {
                return false;
            }
            RouteCheckResult rc = routeCheck(text, tops, spans, cardIndex, card[0], prefs);
            if (!rc.matched && !debugForceRoute) {
                if (rc.retryable) {
                    // 解析/网络失败不能判定为不顺路：不进拦截名单，冷却后重试。
                    synchronized (lock) {
                        routeRetryAt.put(signature, System.currentTimeMillis() + ROUTE_RETRY_COOLDOWN_MS);
                    }
                    logPoll(pollLogger, "顺路判定暂不可用(" + cardLabel + "): " + rc.reason);
                    return false;
                }
                rememberRouteRejected(signature);
                logPoll(pollLogger, "顺路过滤拦截(" + cardLabel + "): " + rc.reason);
                return false;
            }
            routeDelivery = rc.deliveryAddress;
            routeSpokenCommunity = rc.spokenCommunity;
            routeNoElevator = rc.noElevatorDelivery;
            routeDetail = debugForceRoute
                    ? "【调试强制】" + (rc.detail.isEmpty() ? rc.reason : rc.detail)
                    : rc.detail;
        }
        synchronized (lock) {
            if (hasRecentOrderLocked(signature)) {
                return false;
            }
            long now = System.currentTimeMillis();
            if (now - lastAlertAt < MIN_ALERT_INTERVAL_MS) {
                // 节流期内不登记指纹，下一轮扫描仍会重新评估这张单，避免漏提醒。
                return false;
            }
            rememberOrderLocked(signature);
            lastAlertAt = now;
        }
        String matchedNoElevatorName = "";
        boolean isNoElevator = routeNoElevator;
        if (floor >= STAIR_FLOOR_ALERT && !isNoElevator && (!routeFiltered || debugForceRoute)) {
            Poi matchedPoi = findMarkedDeliveryPoi(text, tops, spans, cardIndex);
            if (matchedPoi != null && matchedPoi.noElevator) {
                isNoElevator = true;
                matchedNoElevatorName = matchedPoi.name == null ? "" : matchedPoi.name;
            }
        }
        boolean highFloor = floor >= STAIR_FLOOR_ALERT && isNoElevator;
        int alertFloor = highFloor ? floor : 0;
        if (routeFiltered) {
            Log.d(TAG, "新订单且符合顺路条件，触发提醒(" + cardLabel + "): 取货" + card[0]
                    + "米 送货" + card[1] + "米 顺路详情: " + routeDetail
                    + " 播报小区: [" + (routeSpokenCommunity == null ? "" : routeSpokenCommunity) + "]"
                    + (highFloor ? " 高层无电梯" + floor + "楼" : ""));
            AlertSender.sendRoute(appContext, card[0], card[1], alertFloor,
                    highPrice ? priceCents : -1, cardLabel + "；" + routeDetail,
                    routeDelivery, routeSpokenCommunity);
            int cardTop = OrderParser.parseCardTop(spans, cardIndex);
            String banner = (highFloor ? "⚠️ " : "🚗 ") + cardLabel + "顺路"
                    + (highFloor ? "｜高层无电梯 " + floor + "楼" : "")
                    + (routeDelivery.isEmpty() ? "" : "｜送往：" + routeDelivery);
            FloatingStatus.showRouteOverlay(appContext, banner, cardTop, alertFloor);
        } else if (highPrice) {
            Log.d(TAG, "新订单且为高价单，重点提醒(" + cardLabel + "): 取货" + card[0] + "米 送货"
                    + card[1] + "米 价格" + priceCents + "分" + (highFloor ? " 高层无电梯" + floor + "楼" : ""));
            AlertSender.sendHighPrice(appContext, card[0], card[1], priceCents, alertFloor);
            if (highFloor) {
                FloatingStatus.showHighFloorOverlay(appContext,
                        "⚠️ " + cardLabel + " 高价单·高层无电梯 " + floor + "楼"
                                + (matchedNoElevatorName.isEmpty() ? "" : "｜" + matchedNoElevatorName));
            }
        } else {
            Log.d(TAG, "新订单且符合条件，触发提醒(" + cardLabel + "): 取货" + card[0] + "米 送货"
                    + card[1] + "米" + (highFloor ? " 高层无电梯" + floor + "楼" : ""));
            AlertSender.send(appContext, card[0], card[1], alertFloor);
            if (highFloor) {
                FloatingStatus.showHighFloorOverlay(appContext,
                        "⚠️ " + cardLabel + " 高层无电梯 " + floor + "楼"
                                + (matchedNoElevatorName.isEmpty() ? "" : "｜" + matchedNoElevatorName));
            }
        }
        return true;
    }

    /** 骑手距离目标点在此半径（米）内视为已到达目标附近，不再免检放行远距离单子。 */
    private static final double ARRIVED_TARGET_RADIUS_M = 500.0;
    /** 已在目标点附近时，仅允许送货点同样在目标点附近的单子（米）。 */
    private static final double ARRIVED_DELIVERY_CAP_M = 800.0;

    /** 顺路比对结果。matched=false 时 reason 说明拦截原因；matched=true 时 detail 用于提醒文案。 */
    private static class RouteCheckResult {
        boolean matched;
        /** true 表示因地址解析/网络失败而无法判定，不能当作“不顺路”缓存，需稍后重试。 */
        boolean retryable;
        String reason = "";
        String detail = "";
        String deliveryAddress = "";
        String spokenCommunity = "";
        boolean noElevatorDelivery;
    }

    /** 普通单/高价单的本地地点库匹配：按送货地址文字查找已登记小区，用于判定无电梯属性。 */
    private Poi findMarkedDeliveryPoi(String text, List<Integer> tops,
                                      List<OrderParser.ScreenTextSpan> spans, int cardIndex) {
        String[] addresses = spans != null && !spans.isEmpty()
                ? OrderParser.parseCardAddresses(spans, cardIndex)
                : null;
        if (addresses == null) {
            addresses = OrderParser.parseCardAddresses(text, tops, cardIndex);
        }
        if (addresses == null || addresses[1] == null || addresses[1].isEmpty()) return null;
        return RouteMatcher.findMarkedPoi(PoiDb.get(appContext).allPois(), addresses[1]);
    }

    /**
     * 把订单取货/送货地址解析成坐标，与设置的希望取货/送货点做顺路比对。
     * 只在后台线程调用（内部会走高德同步反查）。
     */
    private RouteCheckResult routeCheck(String text, List<Integer> tops,
                                        List<OrderParser.ScreenTextSpan> spans, int cardIndex,
                                        int cardPickupMeters, SharedPreferences prefs) {
        RouteCheckResult result = new RouteCheckResult();
        float pickupLat = prefs.getFloat(RoutePreferenceActivity.KEY_ROUTE_PICKUP_LAT, Float.NaN);
        float pickupLng = prefs.getFloat(RoutePreferenceActivity.KEY_ROUTE_PICKUP_LNG, Float.NaN);
        float deliveryLat = prefs.getFloat(RoutePreferenceActivity.KEY_ROUTE_DELIVERY_LAT, Float.NaN);
        float deliveryLng = prefs.getFloat(RoutePreferenceActivity.KEY_ROUTE_DELIVERY_LNG, Float.NaN);
        if (Float.isNaN(deliveryLat) || Float.isNaN(deliveryLng)) {
            result.reason = "顺路偏好坐标未保存，请重新打开设置页保存";
            return result;
        }
        String[] addresses = spans != null && !spans.isEmpty()
                ? OrderParser.parseCardAddresses(spans, cardIndex)
                : null;
        if (addresses == null) {
            addresses = OrderParser.parseCardAddresses(text, tops, cardIndex);
        }
        if (addresses == null) {
            result.reason = "未解析到订单取货/送货地址（第" + (cardIndex + 1) + "卡结构不匹配）";
            result.retryable = true;
            return result;
        }
        RouteGeocoder geocoder = getGeocoder();
        geocoder.refreshRegion();
        RouteMatcher.GeoPoint orderPickup = geocoder.resolve(addresses[0]);
        RouteMatcher.GeoPoint orderDelivery = geocoder.resolve(addresses[1]);
        Log.d(TAG, "顺路地址解析(第" + (cardIndex + 1) + "单): 取货[" + addresses[0] + "]="
                + (orderPickup == null ? "失败" : orderPickup.lat + "," + orderPickup.lng)
                + " 送货[" + addresses[1] + "]="
                + (orderDelivery == null ? "失败" : orderDelivery.lat + "," + orderDelivery.lng));
        if (orderPickup == null || orderDelivery == null) {
            result.reason = "订单地址无法解析（取货"
                    + (orderPickup == null ? "失败" : "OK") + "，送货"
                    + (orderDelivery == null ? "失败" : "OK")
                    + "）：未标记且高德反查失败，可在地点管理中补充标记";
            result.retryable = true;
            return result;
        }
        boolean hasFixedPickup = !Float.isNaN(pickupLat) && !Float.isNaN(pickupLng);
        boolean useCustomPickup = prefs.getBoolean(RoutePreferenceActivity.KEY_ROUTE_USE_CUSTOM_PICKUP, false);
        boolean useLocation = !useCustomPickup || !hasFixedPickup;
        RouteMatcher.GeoPoint refPickup;
        RouteMatcher.GeoPoint liveHere = null;
        String modeNote = "";
        if (useLocation) {
            // 当前位置模式：参考线路 = 骑手当前位置 → 希望送货点（适合回程顺路）。
            RiderLocation rider = RiderLocation.get(appContext);
            rider.ensureStarted();
            RouteMatcher.GeoPoint here = rider.latest();
            if (here != null) {
                refPickup = here;
                liveHere = here;
                modeNote = "（当前位置）";
            } else if (hasFixedPickup) {
                refPickup = new RouteMatcher.GeoPoint(pickupLat, pickupLng);
                modeNote = "（定位不可用，按固定线路）";
            } else {
                result.reason = "等待获取当前位置（未设固定取货点）";
                result.retryable = true;
                return result;
            }
        } else {
            refPickup = new RouteMatcher.GeoPoint(pickupLat, pickupLng);
        }
        RouteMatcher.GeoPoint targetDelivery = new RouteMatcher.GeoPoint(deliveryLat, deliveryLng);
        RouteMatcher.Route prefRoute = new RouteMatcher.Route(refPickup, targetDelivery);
        RouteMatcher.Route orderRoute = new RouteMatcher.Route(orderPickup, orderDelivery);
        int pickupLimit = prefs.getInt(RouteTestActivity.KEY_PICKUP_LIMIT, RouteTestActivity.DEFAULT_PICKUP_LIMIT);
        int deliveryLimit = prefs.getInt(RouteTestActivity.KEY_DELIVERY_LIMIT, RouteTestActivity.DEFAULT_DELIVERY_LIMIT);
        int angleLimit = prefs.getInt(RouteTestActivity.KEY_ANGLE_LIMIT, RouteTestActivity.DEFAULT_ANGLE_LIMIT);
        RouteMatcher.CompareResult cr = RouteMatcher.compare(
                prefRoute, orderRoute, pickupLimit, deliveryLimit, angleLimit);
        String angleText = cr.angleDegrees < 0 ? "不可算"
                : String.format(Locale.CHINA, "%.1f度", cr.angleDegrees);
        String cleanDelivery = cleanDisplayDelivery(addresses[1]);
        String spoken = AudioAlertPlayer.resolveSpokenCommunity(appContext, cleanDelivery, orderDelivery);
        if (!spoken.isEmpty() && !cleanDelivery.contains(spoken)) {
            cleanDelivery = spoken + "（" + cleanDelivery + "）";
        }
        result.deliveryAddress = cleanDelivery;
        result.spokenCommunity = spoken;
        Poi matchedPoi = RouteMatcher.findMatchedPoiForDelivery(
                PoiDb.get(appContext).allPois(), addresses[1], orderDelivery);
        result.noElevatorDelivery = matchedPoi != null && matchedPoi.noElevator;
        Log.d(TAG, "送货地点库匹配: [" + addresses[1] + "] -> "
                + (matchedPoi == null ? "未命中" : matchedPoi.name + "(noElevator=" + matchedPoi.noElevator + ")"));

        boolean matched = cr.matched;
        String extraRejectReason = "";

        // 1) 取货坐标防跑偏校验：若有实时定位且卡片给出了取货距离，解析出的取货点不能离谱偏远
        if (liveHere != null && cardPickupMeters > 0) {
            double maxPlausiblePickupDist = Math.max(cardPickupMeters * 2.5, cardPickupMeters + 2000.0);
            if (cr.pickupMeters > maxPlausiblePickupDist) {
                matched = false;
                extraRejectReason = "取货坐标疑似跑偏(卡片" + cardPickupMeters + "m，反查距当前"
                        + formatMeters(cr.pickupMeters) + ")";
            }
        }

        // 2) 当前位置回程顺路方向校验：拦掉“已到目标500m内却往远处送”以及“送完仍在我身后”的反方向单子
        if (matched && liveHere != null) {
            double distToTarget = GeoMath.haversineMeters(
                    liveHere.lat, liveHere.lng, targetDelivery.lat, targetDelivery.lng);
            if (distToTarget <= ARRIVED_TARGET_RADIUS_M) {
                double cap = Math.min(deliveryLimit, ARRIVED_DELIVERY_CAP_M);
                if (cr.deliveryMeters > cap) {
                    matched = false;
                    extraRejectReason = "人已在目标附近(距目标" + formatMeters(distToTarget)
                            + ")，送货点距目标" + formatMeters(cr.deliveryMeters) + "过远";
                }
            } else if (cr.deliveryMeters > ARRIVED_TARGET_RADIUS_M) {
                // 送货点不在目标点500m跟前时（如送货上限设了10km按方向找单），必须保证真正往目标方向前进：
                // 同方向越过目标点继续往前 -> forward > 0 且方位一致 -> 放行；
                // 退回身后取货且送完还在身后/侧后方 -> forward <= 0 或方位偏离过大 -> 拦截。
                double forward = RouteMatcher.forwardProjectionMeters(liveHere, targetDelivery, orderDelivery);
                double deliveryHeading = RouteMatcher.angleBetween(
                        prefRoute, new RouteMatcher.Route(liveHere, orderDelivery));
                int maxHeading = Math.max(angleLimit + 15, 60);
                if (!Double.isNaN(forward) && forward <= 0) {
                    matched = false;
                    extraRejectReason = "反方向拦截：送货点在当前位置身后(前进投影" + Math.round(forward) + "m)";
                } else if (deliveryHeading >= 0 && deliveryHeading > maxHeading) {
                    matched = false;
                    extraRejectReason = String.format(Locale.CHINA,
                            "反方向拦截：送货方位偏离目标%.1f度(上限%d度)", deliveryHeading, maxHeading);
                }
            }
        } else if (matched) {
            // 固定参考线路模式：若参考起终点本身重合/极短(<300m)导致无法算夹角，禁止免检放行远距离单
            double refLen = GeoMath.haversineMeters(
                    refPickup.lat, refPickup.lng, targetDelivery.lat, targetDelivery.lng);
            if (refLen < RouteMatcher.MIN_ANGLE_SEGMENT_METERS
                    && cr.deliveryMeters > Math.min(deliveryLimit, ARRIVED_DELIVERY_CAP_M)) {
                matched = false;
                extraRejectReason = "参考起终点过近(" + formatMeters(refLen) + ")无法算方向，送货差"
                        + formatMeters(cr.deliveryMeters) + "过远";
            }
        }

        result.detail = (cleanDelivery.isEmpty() ? "" : "送往：" + cleanDelivery + "｜")
                + "取货差" + formatMeters(cr.pickupMeters) + modeNote
                + "，送货差" + formatMeters(cr.deliveryMeters)
                + "，夹角" + angleText;
        result.matched = matched;
        if (!matched) {
            result.reason = !extraRejectReason.isEmpty() ? extraRejectReason
                    : "取货差" + formatMeters(cr.pickupMeters) + "(上限" + pickupLimit + "m)"
                    + "，送货差" + formatMeters(cr.deliveryMeters) + "(上限" + deliveryLimit + "m)"
                    + "，夹角" + angleText + "(上限" + angleLimit + "度)";
        }
        Log.d(TAG, "顺路比对: " + result.detail + " => "
                + (result.matched ? "顺路" : "不顺路(" + result.reason + ")"));
        return result;
    }

    /** 清理用于顶部弹窗与通知展示的送货地址：保留小区名与几号几层，去掉长配送备注和卡片状态杂字。 */
    private static String cleanDisplayDelivery(String rawAddress) {
        String s = OrderParser.stripLongNoteParentheticals(rawAddress);
        s = OrderParser.stripCardStatusTags(s);
        s = s.replaceAll("^中国\\s*[（(]?\\s*上海\\s*[）)]?\\s*自由贸易试验区\\s*", "");
        return s.replaceAll("\\s+", " ").trim();
    }

    private synchronized RouteGeocoder getGeocoder() {
        if (routeGeocoder == null) {
            routeGeocoder = new RouteGeocoder(appContext);
        }
        return routeGeocoder;
    }

    private boolean hasRecentOrder(String fingerprint) {
        synchronized (lock) {
            return hasRecentOrderLocked(fingerprint);
        }
    }

    private boolean hasRecentOrderLocked(String fingerprint) {
        Long alertedAt = recentOrderFingerprints.get(fingerprint);
        if (alertedAt == null) return false;
        if (System.currentTimeMillis() - alertedAt < ALERT_DEDUP_WINDOW_MS) {
            return true;
        }
        recentOrderFingerprints.remove(fingerprint);
        return false;
    }

    private void rememberOrderLocked(String fingerprint) {
        long now = System.currentTimeMillis();
        java.util.Iterator<java.util.Map.Entry<String, Long>> it =
                recentOrderFingerprints.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue() >= ALERT_DEDUP_WINDOW_MS) {
                it.remove();
            }
        }
        recentOrderFingerprints.put(fingerprint, now);
    }

    private boolean hasRecentRouteRejected(String fingerprint) {
        synchronized (lock) {
            return recentRouteRejectedFingerprints.contains(fingerprint);
        }
    }

    private void rememberRouteRejected(String fingerprint) {
        synchronized (lock) {
            recentRouteRejectedFingerprints.remove(fingerprint);
            recentRouteRejectedFingerprints.add(0, fingerprint);
            while (recentRouteRejectedFingerprints.size() > MAX_RECENT_FINGERPRINTS) {
                recentRouteRejectedFingerprints.remove(recentRouteRejectedFingerprints.size() - 1);
            }
        }
    }

    private static String fallbackFingerprint(String text) {
        if (text == null) return "";
        String s = text.replaceAll("\\d+(?:\\.\\d+)?\\s*(?:公里|千米|km|KM|米|m)", " ");
        s = s.replaceAll("\\d+分钟内", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    private static void logPoll(PollLogger logger, String state) {
        if (logger != null) {
            logger.log(state);
        }
    }

    private static String formatMeters(double meters) {
        if (meters < 1000) {
            return Math.round(meters) + "m";
        }
        return String.format(Locale.CHINA, "%.1fkm", meters / 1000);
    }
}
