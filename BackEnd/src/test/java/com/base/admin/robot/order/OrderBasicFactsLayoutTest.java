package com.base.admin.robot.order;

import com.base.admin.domain.vo.OnlineKfDebaoTraceVO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class OrderBasicFactsLayoutTest {

    @Test
    void orderFactsShareLinesAndSkipBlanks() {
        OnlineKfDebaoTraceVO.OrderTrace hit = new OnlineKfDebaoTraceVO.OrderTrace();
        hit.setOrderNo("SO3290897502467");
        hit.setShopName("XBY自建商城");
        hit.setOrderCategory("销售订单");
        hit.setOrderTime("2026-11-21 10:15:19");
        hit.setGoodsSummary("小羯羊全羊 1件；小羯羊全羊 1件；冰碴驹俐全羊 1件");
        hit.setGoodsCount("3件");
        hit.setThirdDiscountAmount("0");
        hit.setOrderWeight("0");
        String text = OrderErpAssistRobotHandler.formatOrderBasic(hit, null);
        assertEquals("""
                SO3290897502467 · XBY自建商城 · 销售订单
                下单 2026-11-21 10:15:19
                小羯羊全羊 1件；小羯羊全羊 1件；冰碴驹俐全羊 1件（共 3 件）
                让利 0 · 重量 0""", text);
        assertFalse(text.contains("销售"));
        assertFalse(text.contains("—"));
        assertFalse(text.contains("\n\n"));
    }
}
