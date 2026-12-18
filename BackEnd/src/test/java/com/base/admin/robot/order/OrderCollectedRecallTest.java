package com.base.admin.robot.order;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderCollectedRecallTest {

    @Test
    void recallCallbackIsRecognizedAndKeepsOriginalMessageId() {
        assertTrue(OrderCollectedRecallService.looksLikeRecall("recall", "", ""));
        assertTrue(OrderCollectedRecallService.looksLikeRecall("text", "message_recall", "订单"));
        assertTrue(OrderCollectedRecallService.looksLikeRecall("text", "", "撤回了一条消息"));
        assertFalse(OrderCollectedRecallService.looksLikeRecall("text", "", """
                发件人：毛志新18054652286
                收件人：程女士13810889128
                产品：冰碴驹俐全羊 1件
                """));

        assertEquals("msgOriginalId123",
                OrderCollectedRecallService.recalledMessageId("msgRecallEvent", "撤回了一条消息 msgOriginalId123"));
        assertEquals("msgSame",
                OrderCollectedRecallService.recalledMessageId("msgSame", "撤回了一条消息"));
    }
}
