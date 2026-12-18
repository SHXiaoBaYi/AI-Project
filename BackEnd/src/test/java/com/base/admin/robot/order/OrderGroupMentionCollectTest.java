package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderGroupMentionCollectTest {

    @Test
    void mentionTextUsesDeepSeekOrderAndSkipsShortCommands() {
        AtomicInteger calls = new AtomicInteger();
        OrderTextAiAssist ai = new OrderTextAiAssist(null, new ObjectMapper()) {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public Optional<OrderBatch> parse(String text) {
                calls.incrementAndGet();
                if (text.contains("不是订单")) {
                    return Optional.empty();
                }
                return OrderTextAiAssist.parseResponse("""
                        {"ok":true,"kind":"retail","salesperson":"羊小妮","memberName":"韩新刚","memberMobile":"15578870101",
                         "lines":[{"senderName":"韩新刚","senderMobile":"15578870101",
                         "receiverName":"苏先生","receiverMobile":"18908158359",
                         "rawAddress":"四川省成都市成华区府青路一段3号",
                         "productName":"小羯羊精选","quantity":2}]}
                        """);
            }
        };
        OrderGroupMentionCollector collector = new OrderGroupMentionCollector(
                null, null, null, new OrderTextParser(), ai, null, null);

        String stored = collector.prepareMentionText("随便写的一笔，请按模型收");
        assertTrue(stored.contains("收件人"));
        assertTrue(stored.contains("小羯羊精选 2件"), stored);
        assertTrue(stored.contains("营业员：羊小妮"), stored);
        assertTrue(new OrderTextParser().looksLikeOrderText(stored));

        String addon = collector.prepareMentionText("此单申请加单\n随便写的一笔");
        assertTrue(addon.startsWith("加单"), addon);
        assertTrue(addon.contains("苏先生"), addon);

        assertEquals("", collector.prepareMentionText("不是订单，只是问一句"));

        String labeled = """
                不是订单
                发件人：甲13900000001
                收件人：乙13800000001
                地址：浙江省杭州市西湖区文三路1号
                产品：
                全羊 1件
                """;
        assertEquals(labeled.trim(), collector.prepareMentionText(labeled));

        int before = calls.get();
        assertEquals("报单", collector.prepareMentionText("报单"));
        assertEquals("审单", collector.prepareMentionText("审单"));
        assertEquals("下载ERP", collector.prepareMentionText("下载ERP"));
        assertEquals(before, calls.get());
        assertTrue(OrderGroupMentionCollector.isShortCommand("下载ERP"));
        assertFalse(OrderGroupMentionCollector.isShortCommand("随便写的一笔，请按模型收"));
    }
}
