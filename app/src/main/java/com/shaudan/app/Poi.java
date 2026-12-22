package com.shaudan.app;

/** 已标记地点记录（小区/大厦/商家等）。 */
public class Poi {
    public long id;
    public String name;
    public double lat;
    public double lng;
    public String province;
    public String city;
    public String district;
    public String adcode;
    public String poiType;
    public boolean noElevator;
    public long createdAt;

    /** 展示用的行政区标签：区县 > 城市 > 省份。 */
    public String regionLabel() {
        if (district != null && !district.isEmpty()) return district;
        if (city != null && !city.isEmpty()) return city;
        if (province != null && !province.isEmpty()) return province;
        return "";
    }
}
