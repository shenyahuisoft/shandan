package com.shaudan.app;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class OrderParserTest {

    @Test
    public void stripLongNote_keepsBranchAndStripsFloorAndLongRemarks() {
        assertEquals(
                "汉庭酒店（上海张江园区广兰路地铁站店）",
                OrderParser.stripLongNoteParentheticals("汉庭酒店（上海张江园区广兰路地铁站店）"));
        assertEquals(
                "baseLITE佰舍服务式公寓(上海浦东张江店)",
                OrderParser.stripLongNoteParentheticals("baseLITE佰舍服务式公寓(上海浦东张江店) (2层***)"));
        assertEquals(
                "魔兔网咖(五莲路店)",
                OrderParser.stripLongNoteParentheticals("魔兔网咖(五莲路店)（不是网咖二楼 正确位置是正对烧烤摊左边玻璃门宿舍二楼）"));
    }

    @Test
    public void parsePrice_extractsCents() {
        assertEquals(1850, OrderParser.parsePrice("30分钟内送达 ¥18.5 抢单"));
        assertEquals(740, OrderParser.parsePrice("43分钟内 ￥7.4 抢2单"));
    }
}
