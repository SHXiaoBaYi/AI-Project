package com.base.admin.robot.order;

import com.base.admin.robot.RobotMessageLogService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

/**
 * 下单群里 @小灵通 收录文字订单的同一条路径。
 * 后台手动补录必须调用这里，不能另写一套入库。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderGroupMentionCollector {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final OrderInboxService orderInboxService;
    private final OrderStructuredStoreService orderStructuredStoreService;
    private final RobotMessageLogService messageLogService;
    private final OrderTextParser textParser;
    private final OrderTextAiAssist textAiAssist;
    private final OrderGroupMessageStore groupMessageStore;
    private final OrderTradeNoService tradeNoService;

    /**
     * 与群内 @ 收录相同：消息流水、收件箱、改单、结构化订单行。
     * 调用方如果已经写过入站流水，把 {@code writeMessageLog} 设为 false，避免记两次。
     */
    public int collectMentionedText(String conversationId, String staffId, String text, String msgId,
                                    boolean writeMessageLog) {
        return collectMentionedText(conversationId, staffId, text, msgId, writeMessageLog, null, "");
    }

    /**
     * collectedAt、collectorName 用于后台补录：把收录时间和收录人写成群里当时的情况。
     * 时间为空则用现在。收录人为空则不改聊天人。
     */
    public int collectMentionedText(String conversationId, String staffId, String text, String msgId,
                                    boolean writeMessageLog, LocalDateTime collectedAt, String collectorName) {
        String original = text == null ? "" : text.trim();
        if (!StringUtils.hasText(conversationId) || !StringUtils.hasText(original)) {
            return 0;
        }
        if (writeMessageLog) {
            messageLogService.logIn(staffId, conversationId, "2", "", original, msgId);
        }
        if (isShortCommand(original)) {
            return 0;
        }
        String body = prepareMentionText(original);
        if (!StringUtils.hasText(body)) {
            log.info("group mention skipped, not an order cid={}", conversationId);
            return -1;
        }
        boolean change = !body.equals(original)
                ? false
                : OrderWindowMerger.isCorrectionMessage(body) || OrderWindowMerger.looksLikeCorrection(body);
        if (!OrderImportRobotHandler.isTriggerOnly(body) && !OrderAddonIntent.isDoneCommand(body)) {
            orderInboxService.collect(conversationId, staffId, body, collectedAt, msgId);
        }
        if (change) {
            orderInboxService.tryCorrect(conversationId, staffId, original);
        }
        orderStructuredStoreService.saveRawAndLines("COLLECT",
                change ? "group_change" : "group_text", "2",
                conversationId, staffId, msgId, "TEXT", "", body, true);
        alignCollected(conversationId, staffId, msgId, body, original, collectedAt, collectorName);
        if (change || textParser == null || !textParser.looksLikeOrderText(body)) {
            return 0;
        }
        OrderBatch batch = textParser.parse(body);
        return batch.getLines() == null ? 0 : batch.getLines().size();
    }

    /** 改正已收录订单的收录时间或收录人，并让下载 ERP 按这个时间排序。 */
    public void alignCollected(String conversationId, String staffId, String msgId, String content,
                               LocalDateTime collectedAt, String collectorName) {
        alignCollected(conversationId, staffId, msgId, content, content, collectedAt, collectorName);
    }

    private void alignCollected(String conversationId, String staffId, String msgId, String body, String original,
                                LocalDateTime collectedAt, String collectorName) {
        boolean timed = collectedAt != null;
        boolean named = StringUtils.hasText(collectorName);
        if (!timed && !named) {
            return;
        }
        if (!StringUtils.hasText(msgId)) {
            return;
        }
        if (timed) {
            String bizDate = collectedAt.toLocalDate().format(DAY);
            String period = tradeNoService == null
                    ? OrderTradeNoService.defaultPeriod(collectedAt.toLocalTime())
                    : tradeNoService.currentPeriod(collectedAt.toLocalTime());
            orderStructuredStoreService.stampCollectedAt(conversationId, msgId, collectedAt, bizDate, period);
            orderInboxService.stampContentTime(conversationId, body, collectedAt);
            if (StringUtils.hasText(original) && !original.equals(body)) {
                orderInboxService.stampContentTime(conversationId, original, collectedAt);
            }
            messageLogService.stampInbound(conversationId, original, collectedAt);
            messageLogService.stampInbound(conversationId, body, collectedAt);
        }
        long atMillis = collectedAt == null
                ? System.currentTimeMillis()
                : collectedAt.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        groupMessageStore.remember(conversationId, msgId, staffId,
                named ? collectorName.trim() : "", "user", StringUtils.hasText(body) ? body : original, atMillis);
        if (timed) {
            groupMessageStore.stampTime(conversationId, msgId, collectedAt);
        }
        if (named) {
            groupMessageStore.stampSender(conversationId, msgId, collectorName);
        }
    }

    /**
     * 报单、审单、下载 ERP 这类短指令不进模型。其余 @ 文字先交给 DeepSeek。
     * 解析出订单就收成标准正文；模型没识别成订单、规则也不是订单时返回空，不收录。
     * 模型不可用时退回原文，避免漏单。
     */
    public String prepareMentionText(String text) {
        String body = text == null ? "" : text.trim();
        if (!StringUtils.hasText(body) || isShortCommand(body)) {
            return body;
        }
        if (textAiAssist != null && textAiAssist.available()) {
            try {
                Optional<OrderBatch> ai = textAiAssist.parse(body);
                if (ai.isPresent() && ai.get().getLines() != null && !ai.get().getLines().isEmpty()) {
                    OrderBatch parsed = ai.get();
                    int ruleLines = 0;
                    if (textParser != null && textParser.looksLikeOrderText(body)) {
                        OrderBatch rule = textParser.parse(body);
                        ruleLines = rule.getLines() == null ? 0 : rule.getLines().size();
                        if (OrderImportService.keepLabeledMultiOrder(
                                textParser.senderBlockCount(body), ruleLines, parsed.getLines().size())) {
                            return body;
                        }
                        OrderImportService.copyBlankMember(rule, parsed);
                    }
                    OrderProductSummaryCatalog.applyCollectedName(parsed);
                    String formatted = OrderRetailExtras.keepNewMemberLabel(
                            body, OrderImportService.formatCopyText(parsed));
                    if (StringUtils.hasText(formatted)) {
                        if (OrderAddonIntent.isAddonOrder(body) && !formatted.contains("加单")) {
                            formatted = "加单\n" + formatted;
                        }
                        return formatted;
                    }
                }
            } catch (Exception ex) {
                log.warn("group mention AI parse failed: {}", ex.getMessage());
            }
            if (isCorrection(body) || (textParser != null && textParser.looksLikeOrderText(body))) {
                return body;
            }
            return "";
        }
        return body;
    }

    public static boolean isShortCommand(String text) {
        return OrderImportRobotHandler.isTriggerOnly(text)
                || OrderAddonIntent.isDoneCommand(text)
                || StringUtils.hasText(OrderErpAssistRobotHandler.groupWakeAction(text));
    }

    private static boolean isCorrection(String text) {
        return OrderWindowMerger.isCorrectionMessage(text) || OrderWindowMerger.looksLikeCorrection(text);
    }
}
