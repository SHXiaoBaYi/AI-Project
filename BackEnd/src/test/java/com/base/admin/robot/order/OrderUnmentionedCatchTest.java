package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderUnmentionedCatchTest {

    @Test
    void bareAtLooksBackAtMostTwo() {
        assertEquals(2, OrderUnmentionedCatchService.spaceSlots(0));
        assertEquals(1, OrderUnmentionedCatchService.spaceSlots(1));
        assertEquals(0, OrderUnmentionedCatchService.spaceSlots(2));
        assertEquals(0, OrderUnmentionedCatchService.spaceSlots(3));
    }

    @Test
    void onlyFileOrOrderIsCollected() {
        assertTrue(OrderUnmentionedCatchService.collectable("FILE", "收件人：李巧玉", false));
        assertFalse(OrderUnmentionedCatchService.collectable("FILE", "  ", false));
        assertFalse(OrderUnmentionedCatchService.collectable("TEXT", "好的", false));
        assertTrue(OrderUnmentionedCatchService.collectable("TEXT", "收件人：李巧玉", true));
    }

    @Test
    void emptyFileDoesNotBlockSpaceBackfill() {
        assertFalse(OrderUnmentionedCatchService.blocksSpaceBackfill("FILE", "[]"));
        assertFalse(OrderUnmentionedCatchService.blocksSpaceBackfill("FILE", " "));
        assertFalse(OrderUnmentionedCatchService.blocksSpaceBackfill("TEXT", "收件人：李巧玉"));
        assertTrue(OrderUnmentionedCatchService.blocksSpaceBackfill("FILE", "收件人：李巧玉"));
    }

    @Test
    void bareAtKeepsRecentFileWhenCreatorIsMissing() {
        Instant now = Instant.parse("2026-12-15T06:00:00Z");
        OrderGroupFilePullService.GroupFile recent = new OrderGroupFilePullService.GroupFile(
                "f1", "发货单.xlsx", "2026-12-15T05:40:00Z", 100, "");
        OrderGroupFilePullService.GroupFile old = new OrderGroupFilePullService.GroupFile(
                "f2", "昨天.xlsx", "2026-12-14T01:00:00Z", 100, "someone-else");
        List<OrderGroupFilePullService.GroupFile> picked = OrderGroupFilePullService.pickSenderFiles(
                List.of(recent, old), "", "staff-1", now.minus(OrderGroupFilePullService.SENDER_RECENT), 2);
        assertEquals(List.of(recent), picked);
    }

    @Test
    void bareAtOpensGroupSpaceAsTheSender() {
        assertEquals(List.of("union-sender", "union-old"),
                OrderGroupFilePullService.senderFirst("union-sender", List.of("union-old", "union-sender")));
        assertTrue(OrderGroupFilePullService.sameFileSender("union-sender", "union-sender", "staff-1"));
        assertTrue(OrderGroupFilePullService.sameFileSender("staff-1", "union-sender", "staff-1"));
        assertFalse(OrderGroupFilePullService.sameFileSender("union-other", "union-sender", "staff-1"));
    }

    @Test
    void bareAtImageCandidateSkipsSpreadsheets() {
        assertTrue(OrderGroupFilePullService.senderImageCandidate("订单截图.jpg"));
        assertTrue(OrderGroupFilePullService.senderImageCandidate("screenshot.png"));
        assertFalse(OrderGroupFilePullService.senderImageCandidate("发货单.xlsx"));
        assertFalse(OrderGroupFilePullService.senderImageCandidate("说明.pdf"));
    }

    @Test
    void fileCreatorUsesUnionId() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode item = mapper.createObjectNode();
        item.put("creatorId", "union-1");
        assertEquals("union-1", OrderGroupFilePullService.creatorOf(item));
        ObjectNode nested = mapper.createObjectNode();
        nested.putObject("creator").put("unionId", "union-2");
        assertEquals("union-2", OrderGroupFilePullService.creatorOf(nested));
    }
}
