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
        assertEquals("13900001111", trace.getBuyerName());
        assertEquals("13900001111", trace.getBuyerContact());
        assertEquals("3件", trace.getGoodsCount());
        assertEquals("王秀茹", trace.getFollowerName());
        assertTrue(trace.getGoodsSummary().contains("冰碴驹俐全羊 1件"));
        assertTrue(trace.getGoodsSummary().contains("新疆胡杨鸽 2件"));
    }

    @Test
    void senderFillsBuyerWhenOrdererMissingAndSingleGoodsObjectCounts() throws Exception {
        var order = new ObjectMapper().readTree("""
                {
                  "orderNo": "SO281A0902211948",
                  "sendName": "黎晶晶",
                  "sendMobile": "13114096414",
                  "shopName": "吾悦店-精品",
                  "orderTypeName": "普通订单",
                  "thirdDiscountAmount": "1.50",
                  "orderWeight": "8.2",
                  "orderSourceName": "手工录入",
                  "packageWeight": "8.5",
                  "sellerMessage": "营业员：小雪",
                  "buyerMessage": "请放门口",
                  "platformRemark": "平台加急",
                  "systemRemark": "系统已审",
                  "ordersGoods": {"platformGoodsName": "冰碴驹俐全羊", "quantity": 2}
                }
                """);
        var trace = DebaoPopClient.toOrderTrace(order, "SF1", "SF");
        assertEquals("小雪", trace.getSalesperson());
        assertEquals("黎晶晶", trace.getSenderName());
        assertEquals("黎晶晶", trace.getBuyerName());
        assertEquals("13114096414", trace.getBuyerContact());
        assertEquals("冰碴驹俐全羊 2件", trace.getGoodsSummary());
        assertEquals("2件", trace.getGoodsCount());
        assertEquals("吾悦店-精品", trace.getShopName());
        assertEquals("普通订单", trace.getOrderCategory());
        assertEquals("1.50", trace.getThirdDiscountAmount());
        assertEquals("8.2", trace.getOrderWeight());
        assertEquals("手工录入", trace.getOrderSource());
        assertEquals("8.5", trace.getPackageWeight());
        assertEquals("营业员：小雪", trace.getSellerMessage());
        assertEquals("请放门口", trace.getBuyerMessage());
        assertEquals("SF1", trace.getLogisticsNo());
        assertEquals("平台加急", trace.getPlatformRemark());
        assertEquals("系统已审", trace.getSystemRemark());
    }

    @Test
    void orderNoWebFilterQuerySendsWebOrderFields() {
        var biz = DebaoPopClient.orderNoWebFilterQuery("2026-11-15 00:00:00", "2026-12-15 00:00:00",
                " SO281A0902929669 ");
        assertEquals("SO281A0902929669", biz.get("orderNo"));
        assertEquals("SO281A0902929669", biz.get("orderNoNew"));
        assertEquals(0, biz.get("orderNoSelectType"));
        assertEquals("2026-11-15 00:00:00", biz.get("beginDate"));
        assertEquals("2026-12-15 00:00:00", biz.get("endDate"));
        assertTrue(!biz.containsKey("timeType"));
        assertTrue(!biz.containsKey("shopId"));
        assertTrue(!biz.containsKey("orderStatus"));
    }

    @Test
    void orderListQueryDoesNotSendOrderNo() {
        var biz = DebaoPopClient.orderListQuery(1, "2026-11-14 00:00:00", "2026-12-14 00:00:00",
                "0", null, "SO281A0902211948", "", true);
        assertEquals("0", biz.get("timeType"));
        assertTrue(!biz.containsKey("orderNo"));
        assertTrue(!biz.containsKey("platformOrderNo"));
        var wide = DebaoPopClient.orderListQuery(1, "2026-11-14 00:00:00", "2026-12-14 00:00:00",
                "0", null, "SO281A0902211948", "", false);
        assertTrue(!wide.containsKey("orderNo"));
        assertTrue(!wide.containsKey("platformOrderNo"));
    }

    @Test
    void orderStatusQueryConfirmsTheOrderBeforeListing() throws Exception {
        var biz = DebaoPopClient.orderStatusQuery(" SO281A0902929669 ");
        var orderNoList = (java.util.List<?>) biz.get("orderNoList");
        assertEquals(1, orderNoList.size());
        assertEquals("SO281A0902929669", orderNoList.get(0));
        var root = new ObjectMapper().readTree("""
                {
                  "success": true,
                  "msg": "操作成功",
                  "data": {
                    "total": 1,
                    "data": [
                      {
                        "orderNo": "SO281A0902929669",
                        "orderStatus": "1",
                        "platformRefundStatus": "0",
                        "logisticsNoFlag": "1",
                        "storageExceptionStatus": "2"
                      }
                    ]
                  }
                }
                """);
        assertTrue(DebaoPopClient.orderStatusContains(root, "so281a0902929669"));
        assertTrue(!DebaoPopClient.orderStatusContains(root, "SO281A0902929668"));
        var missing = new ObjectMapper().readTree("""
                {"success":true,"data":{"total":0,"data":[]}}
                """);
        assertTrue(!DebaoPopClient.orderStatusContains(missing, "SO281A0902929669"));
    }

    @Test
    void orderNoLookupWalksOneDayAtATimeNewestFirst() {
        var now = java.time.LocalDateTime.of(2026, 12, 15, 12, 19, 0);
        var today = DebaoPopClient.orderNoDayRange(now, 0);
        assertEquals("2026-12-15 00:00:00", today[0]);
        assertEquals("2026-12-15 12:19:00", today[1]);
        var yesterday = DebaoPopClient.orderNoDayRange(now, 1);
        assertEquals("2026-12-14 00:00:00", yesterday[0]);
        assertEquals("2026-12-14 23:59:59", yesterday[1]);
        assertEquals(90, DebaoPopClient.ORDER_NO_QUARTER_DAYS);
        var quarterEdge = DebaoPopClient.orderNoDayRange(
                java.time.LocalDateTime.of(2026, 12, 18, 15, 27, 0), 4);
        assertEquals("2026-12-14 00:00:00", quarterEdge[0]);
        assertEquals("2026-12-14 23:59:59", quarterEdge[1]);
        var older = DebaoPopClient.orderNoDayRange(now, 400);
        assertEquals("2025-11-10 00:00:00", older[0]);
        assertEquals("2025-11-10 23:59:59", older[1]);
        var biz = DebaoPopClient.orderNoDayQuery(today[0], today[1]);
        assertEquals(1, biz.get("pageIndex"));
        assertEquals(DebaoPopClient.ORDER_NO_DAY_PAGE_SIZE, biz.get("pageSize"));
        assertEquals("0", biz.get("timeType"));
        assertTrue(!biz.containsKey("orderNo"));
        assertTrue(!biz.containsKey("platformOrderNo"));
        assertEquals(1, DebaoPopClient.orderNoPageCount(57, 500));
        assertEquals(1, DebaoPopClient.orderNoPageCount(500, 500));
        assertEquals(2, DebaoPopClient.orderNoPageCount(600, 500));
        assertEquals(2, DebaoPopClient.orderNoPageCount(1000, 500));
    }

    @Test
    void shortPageStillContinuesWhenTotalIsLarger() {
        assertTrue(DebaoPopClient.orderPageHasMore(5, 5, 200, 800));
        assertTrue(!DebaoPopClient.orderPageHasMore(800, 5, 200, 800));
        assertTrue(!DebaoPopClient.orderPageHasMore(20, 20, 200, -1));
        assertTrue(DebaoPopClient.orderPageHasMore(200, 200, 200, -1));
        assertTrue(!DebaoPopClient.orderPageHasMore(0, 0, 5, 100));
        assertTrue(DebaoPopClient.orderPageHasMore(500, 500, 500, 1200));
        assertTrue(!DebaoPopClient.orderPageHasMore(1200, 200, 500, 1200));
    }

    @Test
    void orderNoMatchesOnlyTheOrderNoField() throws Exception {
        var mapper = new ObjectMapper();
        var hit = mapper.readTree("{\"orderNo\":\"SO281A0902211948\",\"platformOrderNo\":\"其他\"}");
        var platformOnly = mapper.readTree("{\"orderNo\":\"ERP-1\",\"platformOrderNo\":\"SO281A0902211948\"}");
        var prefix = mapper.readTree("{\"orderNo\":\"SO281A0902211948-1\"}");
        assertTrue(DebaoPopClient.orderIdHit(hit, "SO281A0902211948", ""));
        assertTrue(DebaoPopClient.orderIdHit(hit, "so281a0902211948", ""));
        assertTrue(!DebaoPopClient.orderIdHit(platformOnly, "SO281A0902211948", ""));
        assertTrue(!DebaoPopClient.orderIdHit(prefix, "SO281A0902211948", ""));
        var wrapped = mapper.readTree("{\"order\":{\"orderNo\":\"SO3290897502467\"}}");
        assertTrue(DebaoPopClient.orderIdHit(wrapped, "SO3290897502467", ""));
    }

    @Test
    void ordersListRowMapsDisplayFieldsAndWaybill() throws Exception {
        var order = new ObjectMapper().readTree("""
                {
                  "orderNo": "SO3290897502467",
                  "tradeNo": "2006666626111800001",
                  "shopName": "XBY自建商城",
                  "sourceCreateDate": "2026-11-21 10:15:19",
                  "createDate": "2026-11-21 10:15:19",
                  "payDate": "2026-11-18 18:05:56",
                  "goodsWeight": 0,
                  "platformAgioAmount": 0,
                  "orderAgioAmount": 12,
                  "systemLogisticsCompanyCode": null,
                  "logisticsNo": null,
                  "receiverName": "测试员",
                  "receiverMobile": "13669927007",
                  "buyerNick": "",
                  "warehouseName": "MNY门店仓库",
                  "orderKind": "销售订单",
                  "remark": null,
                  "sellerMessage": "",
                  "buyerMessage": "",
                  "sendName": null,
                  "goodsNum": null,
                  "platformCode": "98",
                  "ordersGoodsList": [
                    {"platformGoodsName": "小羯羊全羊", "quantity": 1, "goodsName": null},
                    {"platformGoodsName": "小羯羊全羊", "quantity": 1, "goodsName": null},
                    {"platformGoodsName": "冰碴驹俐全羊", "quantity": 1, "goodsName": null}
                  ]
                }
                """);
        var trace = DebaoPopClient.toOrderTrace(order, "", "");
        assertEquals("SO3290897502467", trace.getOrderNo());
        assertEquals("2026-11-21 10:15:19", trace.getOrderTime());
        assertEquals("XBY自建商城", trace.getShopName());
        assertEquals("小羯羊全羊 1件；小羯羊全羊 1件；冰碴驹俐全羊 1件", trace.getGoodsSummary());
        assertEquals("3件", trace.getGoodsCount());
        assertEquals("销售订单", trace.getOrderCategory());
        assertEquals("0", trace.getThirdDiscountAmount());
        assertEquals("0", trace.getOrderWeight());
        assertEquals("", trace.getSalesperson());
        assertEquals("", trace.getSenderName());
        assertEquals("", trace.getBuyerName());
        assertEquals("", trace.getBuyerContact());
        assertEquals("", trace.getOrderSource());
        assertEquals("", trace.getPackageWeight());
        assertEquals("", trace.getLogisticsNo());
        assertEquals("", DebaoPopClient.waybillOf(order)[0]);
        assertEquals("", DebaoPopClient.waybillOf(order)[1]);

        var shipped = order.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) shipped).put("logisticsNo", "SF3290897502467");
        ((com.fasterxml.jackson.databind.node.ObjectNode) shipped).put("systemLogisticsCompanyCode", "01");
        assertEquals("SF3290897502467", DebaoPopClient.waybillOf(shipped)[0]);
        assertEquals("01", DebaoPopClient.waybillOf(shipped)[1]);
    }

    @Test
    void nestedGoodsShopDoesNotReplaceOrderHeader() throws Exception {
        var order = new ObjectMapper().readTree("""
                {
                  "orderNo": "SO281A0902710366",
                  "buyerNick": "黎晶晶",
                  "shopName": "吾悦店-精品",
                  "ordersGoods": [
                    {"platformGoodsName": "乳羔羊全羊", "quantity": 1, "shopName": "别的店", "buyerNick": "张三"}
                  ]
                }
                """);
        var trace = DebaoPopClient.toOrderTrace(order, "", "");
        assertEquals("黎晶晶", trace.getBuyerName());
        assertEquals("吾悦店-精品", trace.getShopName());
        assertEquals("乳羔羊全羊 1件", trace.getGoodsSummary());
    }
}
