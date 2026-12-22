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
    /** 未写明具体层数但写明“楼顶 / 顶楼 / 顶层”时，按 6 层处理。 */
    private static final Pattern TOP_FLOOR = Pattern.compile("楼顶|顶楼|顶层");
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
            "接受转单|立即抢单|马上抢单|去抢单|抢这单|抢\\d+单|抢单");
    /** 通过房号推断楼层时，与最上面一张卡的距离文字允许的最大屏幕纵向距离。 */
    private static final int ROOM_PROXIMITY_PX = 900;
    /** 楼层上限，避免把异常大数字当成楼层。 */
    private static final int MAX_FLOOR = 200;
    /** 价格文字与最上面一张卡的距离文字允许的最大屏幕纵向距离。 */
    private static final int PRICE_PROXIMITY_PX = 900;

    /** 单个节点完全就是距离文字（如 2.0km / 673m）。 */
    private static final Pattern NODE_DISTANCE = Pattern.compile(
            "\\d+(?:\\.\\d+)?\\s*(?:公里|千米|km|KM|米|m)", Pattern.CASE_INSENSITIVE);
    /** 同一行或紧邻行文字合并使用的纵向容差。 */
    private static final int ROW_MERGE_PX = 24;
    /** 底部操作条/列表标签等与地址无关的短词。 */
    private static final Pattern NOISE_CHIP = Pattern.compile(
            "零售|立即上线|刷新订单|跑单中心|待抢单|待取货|待送达|已送达|已取消|全部");
    /** 订单卡片上的状态标签与活动角标杂字（不属于地址本身）。 */
    private static final Pattern CARD_STATUS_TAGS = Pattern.compile(
            "商户已出货(?:[（(]出餐宝[）)])?|已出货|出餐宝|已到店|不能转单|1对1急送|优送|冲单奖|准时宝|最短|\\d+小时|[（(]\\s*[)）]|(?<![去待已确认])送达");
    /** 订单详情页的特征词（不依赖底部 tab 栏即可识别详情页）。 */
    private static final String[] DETAIL_PAGE_MARKERS = {
            "物品清单", "商品清单", "找店指引", "顾客备注", "订单详情", "订单信息",
            "取送路线示意", "收入明细", "距取"
    };
    /** 详情页送货地址块下方的停止标记，遇到即表示送货地址已结束。 */
    private static final String[] DETAIL_STOP_MARKERS = {
            "收货人", "尾号", "特殊配送要求", "顾客备注", "商家备注", "备注：", "备注:",
            "物品清单", "商品清单", "商品信息", "订单信息", "订单号", "收入明细",
            "配送费", "预计收入", "联系顾客", "拨打电话", "去送达", "确认到店",
            "确认取货", "确认送达", "选择签收方式", "遇到问题", "转单", "已到店",
            "抢这单", "抢单", "接受转单", "小费"
    };
    private static final Pattern GRAB_N_ORDERS = Pattern.compile("抢\\d+单");
    private static final Pattern STANDALONE_NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");
    private static final Pattern STANDALONE_UNIT = Pattern.compile("(?i)(?:km|公里|千米|米|m)");
    /** 括号里的楼层/楼栋/门牌/脱敏信息，以及带明显配送指引的长备注（保留分店名如“(上海浦东张江高科店)”）。 */
    private static final Pattern PAREN_ANY = Pattern.compile("[（(]([^）()]+)[）)]");
    private static final Pattern PAREN_UNCLOSED_TAIL = Pattern.compile("[（(]([^）()]+)$");
    private static final Pattern PAREN_FLOOR_OR_BUILDING = Pattern.compile(
            ".*(?:\\*{2,}|\\d+\\s*[楼层層栋幢座室]|单元|号楼).*");
    private static final Pattern PAREN_DELIVERY_NOTE = Pattern.compile(
            ".*(?:不是|正确位置|对面|左边|右边|门口|里面|后面|旁边|楼上|楼下|到了|敲门|电瓶车|货梯|电梯|宿舍|保安|前台|联系|电话|备注).*");

    private OrderParser() {
    }

    /** 有坐标的文字片段，用于按屏幕位置切分订单首卡的取货/送货地址。 */
    public static final class ScreenTextSpan {
        public final String text;
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;

        public ScreenTextSpan(String text, int left, int top, int right, int bottom) {
            this.text = text == null ? "" : text;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }
    }
    /**
     * 有坐标版本：先找距离节点，再按 Y 坐标切出最上面一张卡的取货地址与送货地址。
     */
    static String[] parseFirstCardAddresses(List<ScreenTextSpan> spans) {
        return parseCardAddresses(spans, 0);
    }

    /** 有坐标版本：切出第 cardIndex 张卡的 {取货地址, 送货地址}。 */
    static String[] parseCardAddresses(List<ScreenTextSpan> spans, int cardIndex) {
        if (spans == null || spans.isEmpty() || cardIndex < 0) return null;
        List<ScreenTextSpan> sorted = sortSpans(spans);
        boolean[] distanceSpan = new boolean[sorted.size()];
        List<Integer> pairs = buildSpanCardPairs(sorted, distanceSpan);
        int base = cardIndex * 3;
        if (base + 2 >= pairs.size()) return null;
        ScreenTextSpan firstDistance = sorted.get(pairs.get(base));
        ScreenTextSpan secondDistance = sorted.get(pairs.get(base + 1));
        int cardEndTop = pairs.get(base + 2);
        StringBuilder pickupRaw = new StringBuilder();
        StringBuilder deliveryRaw = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            if (distanceSpan[i]) continue;
            ScreenTextSpan span = sorted.get(i);
            if (span.text.trim().isEmpty()) continue;
            if (span.top >= firstDistance.top - ROW_MERGE_PX
                    && span.top < secondDistance.top - ROW_MERGE_PX) {
                pickupRaw.append(span.text).append(' ');
            } else if (span.top >= secondDistance.top - ROW_MERGE_PX
                    && span.top < cardEndTop - ROW_MERGE_PX) {
                deliveryRaw.append(span.text).append(' ');
            }
        }
        String pickup = cleanAddress(pickupRaw.toString());
        String delivery = cleanAddress(deliveryRaw.toString());
        if (pickup.isEmpty() || delivery.isEmpty()) return null;
        return new String[]{pickup, delivery};
    }

    /** 返回第 cardIndex 张卡在屏幕上的顶部 Y 坐标（px），找不到返回 -1。 */
    static int parseCardTop(List<ScreenTextSpan> spans, int cardIndex) {
        if (spans == null || spans.isEmpty() || cardIndex < 0) return -1;
        List<ScreenTextSpan> sorted = sortSpans(spans);
        List<Integer> pairs = buildSpanCardPairs(sorted, null);
        int base = cardIndex * 3;
        if (base + 2 >= pairs.size()) return -1;
        return sorted.get(pairs.get(base)).top;
    }

    private static List<ScreenTextSpan> sortSpans(List<ScreenTextSpan> spans) {
        List<ScreenTextSpan> sorted = new ArrayList<>(spans);
        sorted.sort((a, b) -> a.top != b.top ? a.top - b.top : a.left - b.left);
        return sorted;
    }

    /**
     * 将屏幕上的距离节点配对为完整订单卡列表（每 3 个 int 一组：{firstDistIdx, secondDistIdx, cardEndTop}）。
     * 若相邻两个距离节点之间隔着另一张卡的顶部时间行（“X分钟内 / HH:mm前”），说明前一个距离是顶部滚出半截的
     * 残卡遗留送货距离，必须跳过它，防止把“上一单送货地址 + 下一单取货商户”错位拼成一张假卡。
     */
    private static List<Integer> buildSpanCardPairs(List<ScreenTextSpan> sorted, boolean[] distanceSpanOut) {
        List<Integer> distanceIndexes = new ArrayList<>();
        List<Integer> headerTops = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            String t = sorted.get(i).text;
            if (isPureDistance(t)) {
                if (distanceSpanOut != null) distanceSpanOut[i] = true;
                distanceIndexes.add(i);
            } else if (isCardHeaderText(t)) {
                headerTops.add(sorted.get(i).top);
            }
        }
        List<Integer> distances = new ArrayList<>();
        int lastTop = Integer.MIN_VALUE;
        for (int index : distanceIndexes) {
            int top = sorted.get(index).top;
            if (distances.isEmpty() || Math.abs(top - lastTop) > ROW_MERGE_PX) {
                distances.add(index);
                lastTop = top;
            }
        }
        List<Integer> pairs = new ArrayList<>();
        int k = 0;
        while (k + 1 < distances.size()) {
            ScreenTextSpan first = sorted.get(distances.get(k));
            ScreenTextSpan second = sorted.get(distances.get(k + 1));
            if (hasHeaderBetweenTops(headerTops, first.top, second.top)) {
                k += 1;
                continue;
            }
            int cardEndTop = (k + 2 < distances.size())
                    ? sorted.get(distances.get(k + 2)).top : Integer.MAX_VALUE;
            for (int hTop : headerTops) {
                if (hTop > second.top + ROW_MERGE_PX && hTop < cardEndTop) {
                    cardEndTop = hTop;
                }
            }
            pairs.add(distances.get(k));
            pairs.add(distances.get(k + 1));
            pairs.add(cardEndTop);
            k += 2;
        }
        return pairs;
    }

    private static boolean isCardHeaderText(String text) {
        if (text == null || text.isEmpty()) return false;
        return NOISE_TIME.matcher(text).find()
                || DEADLINE.matcher(text).find()
                || PRICE_SYMBOL.matcher(text).find()
                || NOISE_BUTTON.matcher(text).find();
    }

    private static boolean hasHeaderBetweenTops(List<Integer> headerTops, int top1, int top2) {
        for (int hTop : headerTops) {
            if (hTop > top1 + ROW_MERGE_PX && hTop < top2 - ROW_MERGE_PX) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPureDistance(String text) {
        if (text == null) return false;
        return NODE_DISTANCE.matcher(normalizeWhitespace(text)).matches();
    }

    /** 去掉括号里的楼层/楼栋/脱敏室号和配送指引长备注，保留分店名（如“(上海浦东张江高科店)”）。 */
    static String stripLongNoteParentheticals(String raw) {
        if (raw == null) return "";
        Matcher m = PAREN_ANY.matcher(raw);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String inner = m.group(1).trim();
            if (shouldStripParenthetical(inner)) {
                m.appendReplacement(sb, " ");
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        String s = sb.toString();
        Matcher tail = PAREN_UNCLOSED_TAIL.matcher(s);
        if (tail.find() && shouldStripParenthetical(tail.group(1).trim())) {
            s = tail.replaceAll(" ");
        }
        return s.replaceAll("\\s+", " ").trim();
    }

    private static boolean shouldStripParenthetical(String inner) {
        if (inner.isEmpty()) return true;
        if (PAREN_FLOOR_OR_BUILDING.matcher(inner).matches()) return true;
        return inner.length() >= 8 && PAREN_DELIVERY_NOTE.matcher(inner).matches();
    }

    /** 判断当前屏幕全文是否为蜂鸟「订单详情」页。 */
    static boolean isOrderDetailPage(String fullText) {
        if (fullText == null || fullText.isEmpty()) return false;
        for (String marker : DETAIL_PAGE_MARKERS) {
            if (fullText.contains(marker)) return true;
        }
        return false;
    }

    /** 区分详情页类型，用于在悬浮按钮上明确提示当前是待取货、待送达还是待抢单详情。 */
    static String detailPageLabel(String fullText) {
        if (fullText != null) {
            if (fullText.contains("选择签收方式") || fullText.contains("确认送达") || fullText.contains("去送达")) {
                return "📌 设为顺路(待送达)";
            }
            if (fullText.contains("确认到店") || fullText.contains("确认取货") || fullText.contains("已到店")) {
                return "📌 设为顺路(待取货)";
            }
        }
        return "📌 设为顺路送货";
    }

    /** 从订单详情页的带坐标文本中提取送货地址（已清洗并去除长备注）。 */
    static String parseDetailDeliveryAddress(List<ScreenTextSpan> spans) {
        if (spans == null || spans.isEmpty()) return null;
        List<ScreenTextSpan> sorted = new ArrayList<>(spans);
        sorted.sort((a, b) -> a.top != b.top ? a.top - b.top : a.left - b.left);

        // 先定位详情卡顶部时间行（如“30分钟内(22:28前)送达”），屏蔽上方地图区域里的“取/送”按钮和距离气泡。
        int headerTop = Integer.MIN_VALUE;
        for (ScreenTextSpan span : sorted) {
            String t = normalizeWhitespace(span.text);
            if ((t.contains("分钟内") || t.contains("送达"))
                    && !t.contains("去送达") && !t.contains("确认送达")
                    && !t.contains("已送达") && !t.contains("待送达")) {
                headerTop = span.top;
                break;
            }
        }
        int minAnchorTop = headerTop != Integer.MIN_VALUE ? headerTop : 150;
        int guideBottom = Integer.MIN_VALUE;
        for (ScreenTextSpan span : sorted) {
            if (span.top <= minAnchorTop) continue;
            String t = normalizeWhitespace(span.text);
            if (t.contains("找店指引") || t.contains("到店指引")) {
                guideBottom = span.bottom;
                break;
            }
        }

        int deliveryStartTop = Integer.MIN_VALUE;
        int songMinTop = guideBottom != Integer.MIN_VALUE ? guideBottom - 40 : minAnchorTop;
        // 1) 优先找卡片内左侧“送 / 送货 / 收”标签
        for (ScreenTextSpan span : sorted) {
            if (span.top <= songMinTop) continue;
            String t = normalizeWhitespace(span.text);
            if (("送".equals(t) || "送货".equals(t) || "收".equals(t))
                    && span.left < 300) {
                deliveryStartTop = span.top - 40;
                break;
            }
        }
        // 2) 次选“找店指引 / 到店指引”底部作为取货段结束
        if (deliveryStartTop == Integer.MIN_VALUE && guideBottom != Integer.MIN_VALUE) {
            deliveryStartTop = guideBottom - 5;
        }
        // 3) 兜底：卡片内取送之间左侧的距离标记（可能是完整“11.0km”或拆分的单位“km”）
        if (deliveryStartTop == Integer.MIN_VALUE) {
            for (ScreenTextSpan span : sorted) {
                if (span.top <= minAnchorTop) continue;
                String t = normalizeWhitespace(span.text);
                if (isPureDistance(t) || (STANDALONE_UNIT.matcher(t).matches()
                        && span.left < 300)) {
                    deliveryStartTop = span.bottom - 5;
                    break;
                }
            }
        }

        int searchEndFrom = deliveryStartTop != Integer.MIN_VALUE ? deliveryStartTop : minAnchorTop;
        int deliveryEndTop = searchEndFrom + 900;
        for (ScreenTextSpan span : sorted) {
            if (span.top <= searchEndFrom) continue;
            String t = normalizeWhitespace(span.text);
            if (containsAnyMarker(t, DETAIL_STOP_MARKERS)) {
                deliveryEndTop = span.top;
                break;
            }
        }

        // 4) 终极兜底：若卡片内没有“送”字/找店指引/距离节点（如“送”是纯图标），
        //    取 headerTop 与 stopMarker 之间的最后一条有效地址文本（即取货店名、取货地址之后的送货地址）。
        if (deliveryStartTop == Integer.MIN_VALUE) {
            int lastAddrTop = Integer.MIN_VALUE;
            for (ScreenTextSpan span : sorted) {
                if (span.top <= minAnchorTop || span.top >= deliveryEndTop) continue;
                String t = normalizeWhitespace(span.text);
                if (t.isEmpty() || isDetailNoiseSpan(t)) continue;
                if (t.contains("分钟内") || t.contains("送达")) continue;
                if (cleanAddress(t).isEmpty()) continue;
                lastAddrTop = span.top;
            }
            if (lastAddrTop == Integer.MIN_VALUE) return null;
            deliveryStartTop = lastAddrTop - ROW_MERGE_PX;
        }

        StringBuilder raw = new StringBuilder();
        for (ScreenTextSpan span : sorted) {
            if (span.top < deliveryStartTop || span.top >= deliveryEndTop) continue;
            String t = normalizeWhitespace(span.text);
            if (t.isEmpty() || isDetailNoiseSpan(t)) continue;
            raw.append(t).append(' ');
        }
        String cleaned = stripLongNoteParentheticals(cleanAddress(raw.toString()));
        if (cleaned.length() < 2) return null;
        return cleaned;
    }

    private static boolean containsAnyMarker(String text, String[] markers) {
        for (String marker : markers) {
            if (text.contains(marker)) return true;
        }
        return GRAB_N_ORDERS.matcher(text).find();
    }

    private static boolean isDetailNoiseSpan(String t) {
        if ("送".equals(t) || "取".equals(t) || "收".equals(t)) return true;
        if ("找店指引".equals(t) || "到店指引".equals(t) || "小度助手".equals(t)
                || "复制".equals(t) || "导航".equals(t) || "电话".equals(t)
                || "查看路线".equals(t) || "地图".equals(t)) {
            return true;
        }
        if (isPureDistance(t)) return true;
        return STANDALONE_NUMBER.matcher(t).matches() || STANDALONE_UNIT.matcher(t).matches();
    }

    private static String normalizeWhitespace(String text) {
        if (text == null) return "";
        return text.replace('\u3000', ' ')
                .replace('\u00A0', ' ')
                .replaceAll("\\s+", " ")
                .trim();
    }

    /**
     * 找出全部距离，按屏幕 Y 坐标从上到下排序。
     * 每张卡有两个距离（取货、送货），第 cardIndex 张卡取 entries[2*i]、entries[2*i+1]。
     */
    /** 无坐标版本（通知文本），按出现顺序取前两个。 */
    static int[] parseFirstCard(String text) {
        return parseFirstCard(text, new ArrayList<>());
    }

    static int[] parseFirstCard(String text, List<Integer> charTops) {
        return parseCard(text, charTops, 0);
    }

    /** 第 cardIndex 张卡（0 起）的 {取货米, 送货米}；不存在返回 null。 */
    static int[] parseCard(String text, List<Integer> charTops, int cardIndex) {
        List<int[][]> cards = pairedDistanceEntries(text, charTops);
        if (cardIndex < 0 || cardIndex >= cards.size()) return null;
        int[][] pair = cards.get(cardIndex);
        return new int[]{pair[0][0], pair[1][0]};
    }

    /** 当前文本里可解析的完整卡片数量（每张卡两个距离，已排除顶部滚出半截的残卡）。 */
    static int cardCount(String text, List<Integer> charTops) {
        return pairedDistanceEntries(text, charTops).size();
    }

    /**
     * 解析最上面一张卡的取货地址文字和送货地址文字（清洗后）。
     * 布局为：取货距离 → 取货店名/地址 → 送货距离 → 送货地点。
     * 返回 {取货地址, 送货地址}；解析不到距离或分段无效时返回 null。
     */
    static String[] parseFirstCardAddresses(String text, List<Integer> charTops) {
        return parseCardAddresses(text, charTops, 0);
    }

    /** 无坐标版本：切出第 cardIndex 张卡的 {取货地址, 送货地址}。 */
    static String[] parseCardAddresses(String text, List<Integer> charTops, int cardIndex) {
        List<int[][]> cards = pairedDistanceEntries(text, charTops);
        if (cardIndex < 0 || cardIndex >= cards.size()) return null;
        int[][] pair = cards.get(cardIndex);
        int pickupEnd = pair[0][3];
        int deliveryStart = pair[1][2];
        int deliveryEnd = pair[1][3];
        int cardEnd = nextCardBoundaryPos(text, cards, cardIndex, deliveryEnd);
        if (pickupEnd >= deliveryStart || deliveryEnd >= cardEnd) return null;
        String pickup = cleanAddress(text.substring(pickupEnd, deliveryStart));
        String delivery = cleanAddress(text.substring(deliveryEnd, cardEnd));
        if (pickup.isEmpty() || delivery.isEmpty()) return null;
        return new String[]{pickup, delivery};
    }

    /** 剥除订单卡片上的非地址状态标签与活动角标杂字。 */
    static String stripCardStatusTags(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = CARD_STATUS_TAGS.matcher(raw).replaceAll(" ");
        s = NOISE_CHIP.matcher(s).replaceAll(" ");
        return s.replaceAll("\\s+", " ").trim();
    }

    /** 地址文字清洗：去掉距离、时间窗、截止时间、价格、按钮词和卡片状态杂字，压缩空白。 */
    private static String cleanAddress(String raw) {
        if (raw == null) return "";
        String s = raw;
        s = s.replaceAll("\\d+(?:\\.\\d+)?\\s*(?:公里|千米|km|KM|米|m)", " ");
        s = NOISE_TIME.matcher(s).replaceAll(" ");
        s = NOISE_DEADLINE.matcher(s).replaceAll(" ");
        s = NOISE_PRICE.matcher(s).replaceAll(" ");
        s = NOISE_BUTTON.matcher(s).replaceAll(" ");
        s = CARD_STATUS_TAGS.matcher(s).replaceAll(" ");
        s = NOISE_CHIP.matcher(s).replaceAll(" ");
        return s.replaceAll("\\s+", " ").trim();
    }

    /** 解析最上面一张卡的价格，单位为分；没有识别到价格时返回 -1。 */
    static int parsePrice(String text) {
        return parsePrice(text, new ArrayList<>());
    }

    static int parsePrice(String text, List<Integer> charTops) {
        return parseCardPrice(text, charTops, 0);
    }

    /** 第 cardIndex 张卡的价格（分），没识别到返回 -1。 */
    static int parseCardPrice(String text, List<Integer> charTops, int cardIndex) {
        List<int[][]> cards = pairedDistanceEntries(text, charTops);
        if (cardIndex < 0 || cardIndex >= cards.size()) {
            return cardIndex == 0 ? firstPrice(text) : -1;
        }
        int[][] pair = cards.get(cardIndex);
        int cardTop = Math.min(pair[0][1], pair[1][1]);
        int maxAllowedTop = (charTops != null && !charTops.isEmpty())
                ? pair[1][1] + ROW_MERGE_PX : Integer.MAX_VALUE;
        int minAllowedTop = (cardIndex > 0 && charTops != null && !charTops.isEmpty())
                ? cards.get(cardIndex - 1)[1][1] : Integer.MIN_VALUE;
        int best = -1;
        long bestDist = Long.MAX_VALUE;
        for (Pattern pattern : new Pattern[]{PRICE_SYMBOL, PRICE_UNIT}) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                int index = Math.min(matcher.start(), charTops.size() - 1);
                int top = index >= 0 ? charTops.get(index) : Integer.MAX_VALUE;
                if (top > maxAllowedTop || top <= minAllowedTop) continue;
                // 跳过“再奖0.5元 / 加价¥3 / 激励费¥1”等局部小额提示，避免误当成订单总价
                String prefix = text.substring(Math.max(0, matcher.start() - 6), matcher.start());
                if (prefix.contains("再奖") || prefix.contains("加价") || prefix.contains("激励")) continue;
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
        return cardFingerprint(text, charTops, 0);
    }

    /** 第 cardIndex 张卡的稳定指纹（去距离/倒计时/活动杂字，用店名+地址+截止时间去重）。 */
    static String cardFingerprint(String text, List<Integer> charTops, int cardIndex) {
        List<int[][]> cards = pairedDistanceEntries(text, charTops);
        if (cardIndex < 0 || cardIndex >= cards.size()) return "";
        int[][] pair = cards.get(cardIndex);
        int cardStart = pair[0][2];
        int deliveryEnd = pair[1][3];
        // 若卡片头上的截止时间（HH:mm前）紧邻该卡取货距离上方，一并纳入指纹增强唯一性
        Matcher deadlineMatcher = DEADLINE.matcher(text);
        while (deadlineMatcher.find()) {
            if (deadlineMatcher.end() <= pair[0][2]
                    && (cardIndex == 0 || deadlineMatcher.start() >= cards.get(cardIndex - 1)[1][3])) {
                cardStart = Math.min(cardStart, deadlineMatcher.start());
            }
        }
        int cardEnd = nextCardBoundaryPos(text, cards, cardIndex, deliveryEnd);
        if (cardEnd <= cardStart) return "";
        String segment = text.substring(cardStart, cardEnd);
        segment = segment.replaceAll("\\d+(?:\\.\\d+)?\\s*(?:公里|千米|km|KM|米|m)", " ");
        segment = segment.replaceAll("\\d+分钟内", " ");
        segment = CARD_STATUS_TAGS.matcher(segment).replaceAll(" ");
        segment = NOISE_CHIP.matcher(segment).replaceAll(" ");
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
        return parseCardFloor(text, charTops, 0);
    }

    /** 第 cardIndex 张卡的送货楼层，没有返回 0。 */
    static int parseCardFloor(String text, List<Integer> charTops, int cardIndex) {
        return parseCardFloor(text, charTops, null, cardIndex);
    }

    /**
     * 解析第 cardIndex 张卡的送货楼层，优先只从该卡的送货地址段提取，
     * 避免取货商家地址里的“1楼/2层”或相邻卡片的楼层覆盖送货楼层。
     */
    static int parseCardFloor(String text, List<Integer> charTops,
                              List<ScreenTextSpan> spans, int cardIndex) {
        String[] addresses = spans != null && !spans.isEmpty()
                ? parseCardAddresses(spans, cardIndex) : null;
        if (addresses == null) {
            addresses = parseCardAddresses(text, charTops, cardIndex);
        }
        if (addresses != null && addresses[1] != null && !addresses[1].isEmpty()) {
            return parseFloorFromDeliveryText(addresses[1]);
        }
        List<int[][]> cards = pairedDistanceEntries(text, charTops);
        if (cardIndex < 0 || cardIndex >= cards.size()) return 0;
        int[][] pair = cards.get(cardIndex);
        int deliveryStart = pair[1][3];
        int cardEnd = nextCardBoundaryPos(text, cards, cardIndex, deliveryStart);
        if (deliveryStart < cardEnd && cardEnd <= text.length()) {
            return parseFloorFromDeliveryText(text.substring(deliveryStart, cardEnd));
        }
        return 0;
    }

    /** 从送货地址文本中提取楼层：优先匹配显式“N楼/N层”，其次“楼顶/顶楼”按6层计，最后从房号推断。 */
    static int parseFloorFromDeliveryText(String deliveryText) {
        if (deliveryText == null || deliveryText.isEmpty()) return 0;
        Matcher floorMatcher = FLOOR.matcher(deliveryText);
        while (floorMatcher.find()) {
            int floor = floorValue(floorMatcher.group(1), true);
            if (floor > 0) return floor;
        }
        if (TOP_FLOOR.matcher(deliveryText).find()) {
            return 6;
        }
        Matcher roomMatcher = ROOM.matcher(deliveryText);
        while (roomMatcher.find()) {
            int floor = floorValue(roomMatcher.group(1), false);
            if (floor > 0) return floor;
        }
        return 0;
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

    /**
     * 将文本中的距离节点配对为完整卡片列表（每项为 {pickupEntry, deliveryEntry}）。
     * 若两个距离之间夹着另一张卡的顶部时间窗/截止时间，则前一个是顶部残卡遗留的孤立送货距离，直接跳过。
     */
    private static List<int[][]> pairedDistanceEntries(String text, List<Integer> charTops) {
        List<int[]> entries = distanceEntries(text, charTops);
        List<int[][]> pairs = new ArrayList<>();
        if (entries.size() < 2) return pairs;
        boolean hasCoords = charTops != null && !charTops.isEmpty();
        List<int[]> headers = collectHeaderAnchors(text, charTops);
        int k = 0;
        while (k + 1 < entries.size()) {
            int[] first = entries.get(k);
            int[] second = entries.get(k + 1);
            if (hasHeaderBetweenEntries(headers, first, second, hasCoords)) {
                k += 1;
                continue;
            }
            pairs.add(new int[][]{first, second});
            k += 2;
        }
        return pairs;
    }

    private static List<int[]> collectHeaderAnchors(String text, List<Integer> charTops) {
        List<int[]> headers = new ArrayList<>();
        if (text == null || text.isEmpty()) return headers;
        for (Pattern p : new Pattern[]{NOISE_TIME, DEADLINE, PRICE_SYMBOL, NOISE_BUTTON}) {
            Matcher m = p.matcher(text);
            while (m.find()) {
                int pos = m.start();
                int top = Integer.MAX_VALUE;
                if (charTops != null && !charTops.isEmpty()) {
                    top = charTops.get(Math.min(pos, charTops.size() - 1));
                }
                headers.add(new int[]{pos, top});
            }
        }
        return headers;
    }

    private static boolean hasHeaderBetweenEntries(List<int[]> headers, int[] first, int[] second,
                                                   boolean hasCoords) {
        for (int[] h : headers) {
            if (hasCoords && first[1] != Integer.MAX_VALUE && second[1] != Integer.MAX_VALUE) {
                if (h[1] > first[1] + ROW_MERGE_PX && h[1] < second[1] - ROW_MERGE_PX) {
                    return true;
                }
            } else if (h[0] > first[3] && h[0] < second[2]) {
                return true;
            }
        }
        return false;
    }

    private static int nextCardBoundaryPos(String text, List<int[][]> cards, int cardIndex, int afterPos) {
        int cardEnd = text.length();
        if (cardIndex + 1 < cards.size()) {
            cardEnd = Math.min(cardEnd, cards.get(cardIndex + 1)[0][2]);
        }
        for (Pattern p : new Pattern[]{NOISE_TIME, DEADLINE, PRICE_SYMBOL, NOISE_BUTTON}) {
            Matcher m = p.matcher(text);
            while (m.find()) {
                if (m.start() > afterPos) {
                    cardEnd = Math.min(cardEnd, m.start());
                    break;
                }
            }
        }
        return cardEnd;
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
