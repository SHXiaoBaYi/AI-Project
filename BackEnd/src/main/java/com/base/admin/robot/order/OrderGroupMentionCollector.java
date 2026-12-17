package com.base.admin.robot.order;

import com.base.admin.robot.RobotMessageLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 下单群里 @小灵通 收录文字订单的同一条路径。
 * 后台手动补录必须调用这里，不能另写一套入库。
 */
@Service
@RequiredArgsConstructor
public class OrderGroupMentionCollector {

    private final OrderInboxService orderInboxService;
    private final OrderStructuredStoreService orderStructuredStoreService;
    private final RobotMessageLogService messageLogService;
    private final OrderTextParser textParser;

    /**
     * 与群内 @ 收录相同：消息流水、收件箱、改单、结构化订单行。
     * 调用方如果已经写过入站流水，把 {@code writeMessageLog} 设为 false，避免记两次。
     */
    public int collectMentionedText(String conversationId, String staffId, String text, String msgId,
                                    boolean writeMessageLog) {
        String body = text == null ? "" : text.trim();
        if (!StringUtils.hasText(conversationId) || !StringUtils.hasText(body)) {
            return 0;
        }
        if (writeMessageLog) {
            messageLogService.logIn(staffId, conversationId, "2", "", body);
        }
        boolean change = OrderWindowMerger.isCorrectionMessage(body)
                || OrderWindowMerger.looksLikeCorrection(body);
        if (!OrderImportRobotHandler.isTriggerOnly(body) && !OrderAddonIntent.isDoneCommand(body)) {
            orderInboxService.collect(conversationId, staffId, body);
        }
        if (change) {
            orderInboxService.tryCorrect(conversationId, staffId, body);
        }
        orderStructuredStoreService.saveRawAndLines("COLLECT",
                change ? "group_change" : "group_text", "2",
                conversationId, staffId, msgId, "TEXT", "", body, true);
        if (change || textParser == null || !textParser.looksLikeOrderText(body)) {
            return 0;
        }
        OrderBatch batch = textParser.parse(body);
        return batch.getLines() == null ? 0 : batch.getLines().size();
    }
}
