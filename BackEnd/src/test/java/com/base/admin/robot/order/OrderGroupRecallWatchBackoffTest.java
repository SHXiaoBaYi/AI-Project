package com.base.admin.robot.order;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderGroupRecallWatchBackoffTest {

    @Test
    void failedSubscribeWaitsBeforeRetry() {
        assertEquals(120_000L, OrderGroupRecallWatch.backoffMs(1));
        assertEquals(300_000L, OrderGroupRecallWatch.backoffMs(2));
        assertEquals(900_000L, OrderGroupRecallWatch.backoffMs(3));
        assertEquals(1_800_000L, OrderGroupRecallWatch.backoffMs(4));
        assertEquals(1_800_000L, OrderGroupRecallWatch.backoffMs(8));
    }

    @Test
    void onlyAReadyWatchThatStayedUpIsTreatedAsStable() {
        assertTrue(OrderGroupRecallWatch.stable(true, 120_000L));
        assertFalse(OrderGroupRecallWatch.stable(true, 30_000L));
        assertFalse(OrderGroupRecallWatch.stable(false, 180_000L));
    }
}
