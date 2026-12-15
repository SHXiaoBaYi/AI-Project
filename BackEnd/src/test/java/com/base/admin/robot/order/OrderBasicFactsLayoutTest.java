package com.base.admin.robot.order;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class OrderBasicFactsLayoutTest {

    @Test
    void memberStaysPointsAndSelfBuyIsSeparate() {
        String text = OrderErpAssistRobotHandler.formatCollectedIdentity(
                "2026-12-10 10:00:00",
                "潘雪梅 13871061923",
                "李四 13900001111",
                "",
                true);
        assertEquals("""
                2026-12-10 10:00:00
                购买人 潘雪梅 13871061923
                会员 李四 13900001111
                自买""", text);
        assertFalse(text.contains("营业员"));
        assertFalse(text.contains("发货"));
        assertFalse(text.contains("下单人"));
    }

    @Test
    void salespersonShownWhenPresent() {
        String text = OrderErpAssistRobotHandler.formatCollectedIdentity(
                "",
                "小巴依 4000005181",
                "潘雪梅 13871061923",
                "李巧玉",
                false);
        assertEquals("""
                购买人 小巴依 4000005181
                会员 潘雪梅 13871061923
                营业员 李巧玉""", text);
        assertFalse(text.contains("自买"));
    }
}
