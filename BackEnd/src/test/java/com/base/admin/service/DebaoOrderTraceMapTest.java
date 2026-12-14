package com.base.admin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DebaoOrderTraceMapTest {

    @Test
    void orderListFieldsFillSalesGoodsBuyerAndFollower() throws Exception {
        var order = new ObjectMapper().readTree("""
                {
                  "orderNo": "SO281A0902211948",
                  "sendName": "李雷",
                  "vipName": "王购买",
                  "buyerNick": "13900001111",
                  "salesMan": {"name": "小雪"},
                  "serviceStaffName": "王秀茹",
                  "sellerMessage": "营业员：小雪",
                  "ordersGoods": [
                    {"platformGoodsName": "冰碴驹俐全羊", "quantity": 1},
                    {"goodsName": "新疆胡杨鸽", "quantity": 2}
                  ]
                }
                """);
        var trace = DebaoPopClient.toOrderTrace(order, "SF1", "SF");
        assertEquals("小雪", trace.getSalesperson());
        assertEquals("李雷", trace.getSenderName());
        assertEquals("王购买", trace.getBuyerName());
        assertEquals("13900001111", trace.getBuyerContact());
        assertEquals("王秀茹", trace.getFollowerName());
        assertTrue(trace.getGoodsSummary().contains("冰碴驹俐全羊 1件"));
        assertTrue(trace.getGoodsSummary().contains("新疆胡杨鸽 2件"));
    }

    @Test
    void orderListQueryKeepsSoOnOrderNoOnly() {
        var biz = DebaoPopClient.orderListQuery(1, "2026-11-14 00:00:00", "2026-12-14 00:00:00",
                "0", null, "SO281A0902211948", "", true);
        assertEquals("SO281A0902211948", biz.get("orderNo"));
        assertEquals("0", biz.get("timeType"));
        assertTrue(!biz.containsKey("platformOrderNo"));
        var wide = DebaoPopClient.orderListQuery(1, "2026-11-14 00:00:00", "2026-12-14 00:00:00",
                "0", null, "SO281A0902211948", "", false);
        assertTrue(!wide.containsKey("orderNo"));
        assertTrue(!wide.containsKey("platformOrderNo"));
    }
}
