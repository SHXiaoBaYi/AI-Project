package com.base.admin.robot.order;

import com.base.admin.domain.vo.OnlineKfDebaoTraceVO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void erpFieldsStayWhenRobotsDidNotCollectTheOrder() {
        OnlineKfDebaoTraceVO.OrderTrace hit = new OnlineKfDebaoTraceVO.OrderTrace();
        hit.setOrderNo("SO281A0902211948");
        hit.setShopName("吾悦店-精品");
        hit.setReceiverName("黎晶晶");
        hit.setReceiverMobile("13114096414");
        hit.setReceiverRegion("浙江省 杭州市 西湖区");
        hit.setReceiverAddress("家门口");
        hit.setGoodsSummary("精品全羊 1件");
        hit.setOrderTime("2026-12-01 09:00:00");
        hit.setSenderName("王秀茹");
        hit.setOrderStatus("1");
        var parsed = new OrderLogisticsUtteranceParser.Parsed(
                "SO281A0902211948", "吾悦店-精品", "黎晶晶", "13114096414",
                "", "", "家门口", "王秀茹", "电话无人接听", "话术");
        String text = OrderErpAssistRobotHandler.erpFacts(hit, parsed);
        assertTrue(text.contains("订单号 SO281A0902211948"), text);
        assertTrue(text.contains("店铺 吾悦店-精品"), text);
        assertTrue(text.contains("收件人 黎晶晶 13114096414"), text);
        assertTrue(text.contains("商品 精品全羊 1件"), text);
        assertTrue(text.contains("发货人 王秀茹"), text);
        assertTrue(text.contains("状态 已审核"), text);
        assertFalse(text.contains("小工具仅支持"));
        assertFalse(text.contains("会员"));
    }

    @Test
    void sameReceiverPhoneShowsEveryCollectedOrder() {
        String older = """
                发件人：张三13800138000
                收件人1：黎晶晶13114096414
                地址：浙江省杭州市西湖区文三路1号
                产品：
                全羊 1件
                积分到：张三13800138000
                营业员：小雪
                """;
        String newer = """
                发件人：王五13900001111
                收件人1：黎晶晶13114096414
                地址：浙江省杭州市西湖区文三路2号
                产品：
                礼盒 1件
                积分到：王五13900001111
                营业员：丹丹
                """;
        List<String> blocks = OrderErpAssistRobotHandler.collectedBlocks(List.of(
                row("2026-12-15 10:00:00", newer),
                row("2026-12-01 09:00:00", older),
                row("2026-12-15 10:00:00", newer)), "13114096414", new OrderTextParser());
        String text = String.join("\n\n", blocks);
        assertEquals(2, blocks.size(), text);
        assertTrue(text.contains("购买人 王五 13900001111"), text);
        assertTrue(text.contains("营业员 丹丹"), text);
        assertTrue(text.contains("商品 礼盒"), text);
        assertTrue(text.contains("购买人 张三 13800138000"), text);
        assertTrue(text.contains("营业员 小雪"), text);
        assertTrue(text.contains("商品 全羊"), text);
        assertTrue(text.contains("会员 王五 13900001111"), text);
        assertTrue(text.contains("会员 张三 13800138000"), text);
    }

    private static java.util.Map<String, Object> row(String time, String text) {
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("create_time", time);
        row.put("normalized_text", text);
        row.put("source_msg_id", "");
        return row;
    }
}
