package com.shaudan.app;

/** 地理计算工具：球面距离与名称归一化。 */
final class GeoMath {

    private static final double EARTH_RADIUS_M = 6371000.0;

    private GeoMath() {
    }

    /** 两点球面距离（米），Haversine 公式。 */
    static double haversineMeters(double lat1, double lng1, double lat2, double lng2) {
        double radLat1 = Math.toRadians(lat1);
        double radLat2 = Math.toRadians(lat2);
        double dLat = radLat2 - radLat1;
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(radLat1) * Math.cos(radLat2)
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1.0, Math.sqrt(a)));
    }

    /** 名称归一化：去首尾空白、全角转半角、去内部空白，用于查重。 */
    static String normalizeName(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (char c : raw.toCharArray()) {
            if (c >= '０' && c <= '９') {
                sb.append((char) ('0' + c - '０'));
            } else if (c >= 'Ａ' && c <= 'Ｚ') {
                sb.append((char) ('A' + c - 'Ａ'));
            } else if (c >= 'ａ' && c <= 'ｚ') {
                sb.append((char) ('a' + c - 'ａ'));
            } else {
                sb.append(c);
            }
        }
        return sb.toString().replaceAll("\\s+", "").trim();
    }
}
