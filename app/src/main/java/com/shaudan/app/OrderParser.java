package com.shaudan.app;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class OrderParser {

    private static final Pattern DISTANCE = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(公里|千米|km|KM|米|m)");
    /** 地址中的楼层写法：6楼 / 6层 / 6 層；排除 76号楼 这种栋号。 */
    private static final Pattern FLOOR = Pattern.compile(
            "([0-9０-９]{1,3})[\\s　]*(?:楼|层|層|[FfＦ])(?![号栋幢座单元])");
    /**
     * 房间号写法：601 / 602 / 1201 等，楼层 = 编号去掉后两位（601→6楼，1201→12楼）。
     * 排除 601号 / 76栋 这种门牌和栋号，以及 782m / 4.2km 这种距离数字，
     * 避免把栋号、距离当成楼层。
     */
    private static final Pattern ROOM = Pattern.compile(
            "(?<![0-9０-９])([0-9０-９]{3,4})(?![0-9０-９米公千号栋幢座mM元￥¥分]|km|楼|层|層)(?:室|房|[A-Za-z])?");
    /** 常见价格写法：¥15.5 / ￥8 / 12.8元 / 6元。 */
    private static final Pattern PRICE_SYMBOL = Pattern.compile(
            "(?:¥|￥|CNY|RMB)[ ]*([0-9]{1,5}(?:[.][0-9]{1,2})?)");
    private static final Pattern PRICE_UNIT = Pattern.compile(
            "([0-9]{1,5}(?:[.][0-9]{1,2})?)[ ]*元");
    /** 送达截止时间：同一订单的稳定标识，如 16:02前。 */
    private static final Pattern DEADLINE = Pattern.compile("([0-9]{1,2}:[0-9]{2})前");
    /** 明确楼层文字与最上面一张卡的距离文字允许的最大屏幕纵向距离。 */
    private static final int FLOOR_PROXIMITY_PX = 1600;
    /** 订单卡里的按钮/价格/时间等噪音文字，地址提取时需要剔除。 */
    private static final Pattern NOISE_TIME = Pattern.compile("\\d+分钟内");
    private static final Pattern NOISE_DEADLINE = Pattern.compile("\\d{1,2}:\\d{2}前");
    private static final Pattern NOISE_PRICE = Pattern.compile(
            "(?:¥|￥)\\s*\\d+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?\\s*元");
    private static final Pattern NOISE_BUTTON = Pattern.compile(
            "接受转单|立即抢单|马上抢单|去抢单|抢单");
    /** 通过房号推断楼层时，与最上面一张卡的距离文字允许的最大屏幕纵向距离。 */
    private static final int ROOM_PROXIMITY_PX = 900;
    /** 楼层上限，避免把异常大数字当成楼层。 */
    private static final int MAX_FLOOR = 200;
    /** 价格文字与最上面一张卡的距离文字允许的最大屏幕纵向距离。 */
    private static final int PRICE_PROXIMITY_PX = 900;

    private OrderParser() {
    }

    /**
     * 找出全部距离，按屏幕 Y 坐标从上到下排序，取最上面一张卡的取货+送货。
     */
    /** 无坐标版本（通知文本），按出现顺序取前两个。 */
    static int[] parseFirstCard(String text) {
        return parseFirstCard(text, new ArrayList<>());
    }

    static int[] parseFirstCard(String text, List<Integer> charTops) {
        List<int[]> entries = distanceEntries(text, charTops);
        if (entries.size() < 2) return null;
        return new int[]{entries.get(0)[0], entries.get(1)[0]};
    }

    /**
     * 解析最上面一张卡的取货地址文字和送货地址文字（清洗后）。
     * 布局为：取货距离 → 取货店名/地址 → 送货距离 → 送货地点。
     * 返回 {取货地址, 送货地址}；解析不到距离或分段无效时返回 null。
     */
    static String[] parseFirstCardAddresses(String text, List<Integer> charTops) {
        List<int[]> entries = distanceEntries(text, charTops);
        if (entries.size() < 2) return null;
        int pickupEnd = entries.get(0)[3];
        int deliveryStart = entries.get(1)[2];
        int deliveryEnd = entries.get(1)[3];
        int cardEnd = text.length();
        Matcher deadlineMatcher = DEADLINE.matcher(text);
        int deadlineIndex = 0;
        while (deadlineMatcher.find()) {
            if (deadlineIndex == 1) {
                cardEnd = Math.min(cardEnd, deadlineMatcher.start());
                break;
            }
            deadlineIndex++;
        }
        if (entries.size() >= 3) cardEnd = Math.min(cardEnd, entries.get(2)[2]);
        if (pickupEnd >= deliveryStart || deliveryEnd >= cardEnd) return null;
        String pickup = cleanAddress(text.substring(pickupEnd, deliveryStart));
        String delivery = cleanAddress(text.substring(deliveryEnd, cardEnd));
        if (pickup.isEmpty() || delivery.isEmpty()) return null;
        return new String[]{pickup, delivery};
    }

    /** 地址文字清洗：去掉距离、时间窗、截止时间、价格和按钮词，压缩空白。 */
    private static String cleanAddress(String raw) {
        if (raw == null) return "";
        String s = raw;
        s = s.replaceAll("\\d+(?:\\.\\d+)?\\s*(?:公里|千米|km|KM|米|m)", " ");
        s = NOISE_TIME.matcher(s).replaceAll(" ");
        s = NOISE_DEADLINE.matcher(s).replaceAll(" ");
        s = NOISE_PRICE.matcher(s).replaceAll(" ");
        s = NOISE_BUTTON.matcher(s).replaceAll(" ");
        return s.replaceAll("\s+", " ").trim();
    }

    /** 解析最上面一张卡的价格，单位为分；没有识别到价格时返回 -1。 */
    static int parsePrice(String text) {
        return parsePrice(text, new ArrayList<>());
    }

    static int parsePrice(String text, List<Integer> charTops) {
        List<int[]> entries = distanceEntries(text, charTops);
        if (entries.size() < 2) {
            return firstPrice(text);
        }
        int cardTop = Math.min(entries.get(0)[1], entries.get(1)[1]);
        int best = -1;
        long bestDist = Long.MAX_VALUE;
        for (Pattern pattern : new Pattern[]{PRICE_SYMBOL, PRICE_UNIT}) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                int index = Math.min(matcher.start(), charTops.size() - 1);
                int top = index >= 0 ? charTops.get(index) : Integer.MAX_VALUE;
                long dist = Math.abs((long) top - cardTop);
                if (dist > PRICE_PROXIMITY_PX) continue;
                int cents = toCents(matcher.group(1));
                if (cents >= 0 && dist < bestDist) {
                    bestDist = dist;
                    best = cents;
                }
            }
        }
        return best;
    }

    private static int firstPrice(String text) {
        int best = -1;
        int bestIndex = Integer.MAX_VALUE;
        for (Pattern pattern : new Pattern[]{PRICE_SYMBOL, PRICE_UNIT}) {
            Matcher matcher = pattern.matcher(text);
            if (matcher.find()) {
                int cents = toCents(matcher.group(1));
                if (cents >= 0 && matcher.start() < bestIndex) {
                    bestIndex = matcher.start();
                    best = cents;
                }
            }
        }
        return best;
    }

    /** 首单稳定指纹：取第一张订单卡上除“取货距离/送货距离/倒计时”外的全部文字
     * （取货店名、取货地址、送货地址、价格、送达截止时间等）。
     *  距离和“X分钟内”会随骑手移动与时间变化，不能参与去重。 */
    static String firstCardFingerprint(String text, List<Integer> charTops) {
        List<int[]> entries = distanceEntries(text, charTops);
        if (entries.size() < 2) return "";
        int cardStart = entries.get(0)[2];
        int cardEnd = text.length();
        Matcher deadlineMatcher = DEADLINE.matcher(text);
        int deadlineIndex = 0;
        while (deadlineMatcher.find()) {
            if (deadlineIndex == 0) {
                cardStart = Math.min(cardStart, deadlineMatcher.start());
            } else {
                cardEnd = Math.min(cardEnd, deadlineMatcher.start());
                break;
            }
            deadlineIndex++;
        }
        if (entries.size() >= 3) cardEnd = Math.min(cardEnd, entries.get(2)[2]);
        if (cardEnd <= cardStart) return "";
        String segment = text.substring(cardStart, cardEnd);
        segment = segment.replaceAll("\\d+(?:\\.\\d+)?\\s*(?:公里|千米|km|KM|米|m)", " ");
        segment = segment.replaceAll("\\d+分钟内", " ");
        segment = segment.replaceAll("\\s+", " ").trim();
        return segment;
    }

    private static int toCents(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (char c : raw.toCharArray()) {
            sb.append(c >= '０' && c <= '９' ? (char) ('0' + c - '０') : c);
        }
        String s = sb.toString();
        int dot = s.indexOf('.');
        try {
            if (dot < 0) {
                return Integer.parseInt(s) * 100;
            }
            String whole = s.substring(0, dot);
            if (whole.isEmpty()) whole = "0";
            String frac = s.substring(dot + 1);
            while (frac.length() > 2) frac = frac.substring(0, frac.length() - 1);
            while (frac.length() < 2) frac += '0';
            return Integer.parseInt(whole) * 100 + Integer.parseInt(frac);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * 取最上面一张卡上出现的楼层（最靠近该卡距离文字的“N楼/N层”）。
     * 没有 floor 概念时返回 0。
     */
    static int parseFloor(String text, List<Integer> charTops) {
        List<int[]> entries = distanceEntries(text, charTops);
        if (entries.size() < 2) return 0;
        int cardTop = Math.min(entries.get(0)[1], entries.get(1)[1]);
        int best = 0;
        long bestScore = Long.MAX_VALUE;
        Matcher floorMatcher = FLOOR.matcher(text);
        while (floorMatcher.find()) {
            int index = Math.min(floorMatcher.start(), charTops.size() - 1);
            int top = index >= 0 ? charTops.get(index) : Integer.MAX_VALUE;
            long dist = Math.abs((long) top - cardTop);
            if (dist > FLOOR_PROXIMITY_PX) continue;
            int floor = floorValue(floorMatcher.group(1), true);
            if (floor > 0 && dist < bestScore) {
                bestScore = dist;
                best = floor;
            }
        }
        if (best > 0) return best;
        Matcher roomMatcher = ROOM.matcher(text);
        while (roomMatcher.find()) {
            int index = Math.min(roomMatcher.start(), charTops.size() - 1);
            int top = index >= 0 ? charTops.get(index) : Integer.MAX_VALUE;
            long dist = Math.abs((long) top - cardTop);
            if (dist > ROOM_PROXIMITY_PX) continue;
            int floor = floorValue(roomMatcher.group(1), false);
            if (floor > 0 && dist < bestScore) {
                bestScore = dist;
                best = floor;
            }
        }
        return best;
    }

    private static int floorValue(String raw, boolean explicitFloor) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (char c : raw.toCharArray()) {
            sb.append(c >= '０' && c <= '９' ? (char) ('0' + c - '０') : c);
        }
        try {
            int value = Integer.parseInt(sb.toString());
            if (value <= 0) return 0;
            if (explicitFloor) {
                return value > MAX_FLOOR ? 0 : value;
            }
            int floor = value / 100;
            return floor > 0 && floor <= MAX_FLOOR ? floor : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static List<int[]> distanceEntries(String text, List<Integer> charTops) {
        Matcher matcher = DISTANCE.matcher(text);
        List<int[]> entries = new ArrayList<>();
        while (matcher.find()) {
            int meters = (int) Math.round(toMeters(matcher.group(1), matcher.group(2)));
            int index = Math.min(matcher.start(), charTops.size() - 1);
            int top = index >= 0 ? charTops.get(index) : Integer.MAX_VALUE;
            entries.add(new int[]{meters, top, matcher.start(), matcher.end()});
        }
        entries.sort(Comparator.comparingInt(entry -> entry[1]));
        return entries;
    }

    private static double toMeters(String value, String unit) {
        double result = Double.parseDouble(value);
        unit = unit.toLowerCase();
        if (unit.contains("公里") || unit.contains("千米") || unit.equals("km")) result *= 1000;
        return result;
    }
}
