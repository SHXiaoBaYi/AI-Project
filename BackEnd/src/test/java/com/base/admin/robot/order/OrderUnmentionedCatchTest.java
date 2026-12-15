package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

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
