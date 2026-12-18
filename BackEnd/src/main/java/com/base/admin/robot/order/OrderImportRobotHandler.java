package com.base.admin.robot.order;

import com.base.admin.robot.RobotProductRules;
import com.base.admin.robot.RobotReply;
import com.base.admin.robot.RobotSessionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.base.admin.service.DingTalkCalendarClient;
import com.base.admin.service.FileStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class OrderImportRobotHandler {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final OrderImportService orderImportService;
    private final OrderInboxService orderInboxService;
    private final RobotSessionService sessionService;
    private final ObjectProvider<DingTalkCalendarClient> dingTalkCalendarClient;
    private final OrderErpFileStore erpFileStore;
    private final OrderShipRobotService orderShipRobotService;
    private final OrderProductSummaryService productSummaryService;
    private final OrderSnapshotService orderSnapshotService;
    private final OrderStructuredStoreService structuredStoreService;
    private final OrderShipExcelReply shipExcelReply;
    private final FileStorageService fileStorageService;
    private final OrderImportConfigService orderImportConfigService;
    private final OrderShipDraftService shipDraftService;
    private final ObjectMapper objectMapper;

    public RobotReply handle(RobotSessionService.Session session, String text, String utteranceType,
                             String conversationType, String conversationId, String staffId,
                             String sessionWebhook) {
        String t = text == null ? "" : text.trim();
        boolean group = "2".equals(conversationType);
        boolean shipChat = orderShipRobotService.generatesShipSheet(group);
        if ("cancel".equals(utteranceType) || "取消".equals(t) || "算了".equals(t)) {
            sessionService.clear(session.sessionKey());
            return RobotReply.text(shipChat ? "已退出生成发货单。" : "已取消生成导入文件。");
        }

        if (RobotProductRules.STATE_WAIT_ORDER.equals(session.state())
                && orderImportService.looksLikeOrderText(t)) {
            sessionService.clear(session.sessionKey());
            if (shipChat) {
                return replyShipCopy(conversationId, staffId, t);
            }
            if (StringUtils.hasText(conversationId)) {
                orderInboxService.collect(conversationId, staffId, t);
            }
            return RobotReply.text("已记下本条订单。");
        }

        if (shipChat && OrderErpAssistRobotHandler.isCapabilityQuestion(t)) {
            sessionService.clear(session.sessionKey());
            return shipCapabilityReply();
        }

        boolean export = "export".equals(utteranceType) || isTriggerOnly(t) || "prompt".equals(utteranceType);
        if (!export) {
            if (shipChat && orderImportService.looksLikeOrderText(t)
                    && !OrderWindowMerger.isCorrectionMessage(t)) {
                sessionService.clear(session.sessionKey());
                return replyShipCopy(conversationId, staffId, t);
            }
            if (StringUtils.hasText(conversationId)) {
                String corrected = orderInboxService.tryCorrect(conversationId, staffId, t);
                if (corrected != null) {
                    sessionService.clear(session.sessionKey());
                    return RobotReply.text(corrected);
                }
            }
            if ((orderImportService.looksLikeOrderText(t) || OrderWindowMerger.isCorrectionMessage(t)
                    || OrderWindowMerger.looksLikeCorrection(t))
                    && StringUtils.hasText(conversationId)) {
                boolean correction = OrderWindowMerger.isCorrectionMessage(t);
                String reply = correction ? orderInboxService.correctionReply(conversationId, t) : "";
                if (shipChat && !correction && orderImportService.looksLikeOrderText(t)) {
                    sessionService.clear(session.sessionKey());
                    return replyShipCopy(conversationId, staffId, t);
                }
                orderInboxService.collect(conversationId, staffId, t);
                sessionService.clear(session.sessionKey());
                if (correction) {
                    return RobotReply.text(reply);
                }
                return RobotReply.text("已记下本条订单。");
            }
            return shipChat
                    ? shipCapabilityReply()
                    : RobotReply.text("请把已确认的订单文字或发货单文件发到群里并 @我。生成导入文件请 @我 发送「生成导入文件」。");
        }

        if (!StringUtils.hasText(conversationId)) {
            return RobotReply.text(shipChat
                    ? "无法识别会话，请发送「生成发货单」。"
                    : "无法识别会话，请在下单群内 @我 发送「生成导入文件」。");
        }

        if (!group && !shipChat) {
            return RobotReply.text("生成发货单请在发货单机器人单聊中发送「生成发货单」。");
        }

        try {
            if (orderImportService.looksLikeOrderText(t) && !isTriggerOnly(t)) {
                orderInboxService.collect(conversationId, staffId, t);
            }
            OrderImportService.PeriodGeneration collected = null;
            OrderImportService.GeneratedFiles generated;
            if (shipChat) {
                collected = orderImportService.generateShipForCollectedPeriod(conversationId);
                generated = collected.files();
            } else {
                generated = orderImportService.generateForGroupWindow(conversationId);
            }
            if (generated.batch().getLines().isEmpty()) {
                sessionService.clear(session.sessionKey());
                String detail = generated.summaryMarkdown();
                if (shipChat) {
                    return RobotReply.text(StringUtils.hasText(detail)
                            ? detail
                            : "当前时段和上个时段都没有已记录的订单。");
                }
                if (StringUtils.hasText(detail) && (detail.contains("拉取") || detail.contains("dws")
                        || detail.contains("失败") || detail.contains("异常") || detail.contains("超时"))) {
                    return RobotReply.text("汇总窗口内未识别到订单。\n" + detail);
                }
                return RobotReply.text(StringUtils.hasText(detail)
                        ? detail
                        : "上个时间段内没有已记录的订单。");
            }
            Delivery delivery = deliverFiles(generated, conversationType, conversationId, staffId, !shipChat);
            if (delivery.ok()) {
                if (shipChat && collected != null && collected.range() != null) {
                    orderInboxService.markPeriodConsumed(conversationId,
                            collected.range().start(), collected.range().endExclusive());
                } else if (!shipChat) {
                    OrderInboxService.PeriodLoad period = orderImportService.previousPeriodOf(conversationId);
                    orderInboxService.markPeriodConsumed(conversationId, period.range().start(), period.range().endExclusive());
                    orderInboxService.markSuccess(conversationId,
                            "period=" + period.range().code()
                                    + ",lines=" + generated.batch().getLines().size()
                                    + ",ok=" + generated.batch().importableCount());
                }
            }
            sessionService.clear(session.sessionKey());
            return RobotReply.text(delivery.message());
        } catch (Exception ex) {
            log.warn("order import failed: {}", ex.getMessage(), ex);
            return RobotReply.text((shipChat ? "生成发货单失败：" : "生成导入文件失败：")
                    + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    /** 发货单机器人：功能说明与建议用法。 */
    public static RobotReply shipCapabilityReply() {
        return RobotReply.text("""
                我是发货单机器人，只在单聊使用。三种用法：

                一、散客
                把带营业员、收件人、货品、地址、发件人的文字发过来。我补全产品和地址，回一段可以直接复制到下单群的文字。

                二、大客户批量
                发清单、表格或文档。地址和商品按整批补。缺发货人、营业员、商品时一次只问一项。回复「终止收集」则这张单作废。齐了回确认图，并回一份标准发货单，可以发到下单群，ERP 订单助手也能识别。

                三、生成发货单
                发「生成发货单」，把这个时段里已经收下的订单合成一个发货单文件。当前时段没有，就用上一段。

                也可直接发：帮助 / 你会什么 / 怎么用""");
    }

    /** 补全后把可复制正文回给发货单单聊，并记下补全结果。 */
    private RobotReply replyShipCopy(String conversationId, String staffId, String text) {
        OrderImportService.ShipCopy copy = orderImportService.completeMessages(java.util.List.of(text));
        if (StringUtils.hasText(conversationId) && StringUtils.hasText(copy.orderText())) {
            orderInboxService.collect(conversationId, staffId, copy.orderText());
            structuredStoreService.saveRawAndLines("SHIP", "ship_dm", "1",
                    conversationId, staffId, "", "TEXT", "", copy.orderText(), true);
        }
        return RobotReply.text(copy.reply());
    }

    /** 时段边界：按上一段 A/B 汇总并回群推 ERP。 */
    public String exportGroupWindow(String openConversationId) {
        return exportGroupWindowSilent(openConversationId);
    }

    public OrderInboxService.PeriodLoad previousPeriod(String openConversationId) {
        return orderImportService.previousPeriodOf(openConversationId);
    }

    /**
     * 时段任务：按本群规则的上一段，回群推送下载ERP、报单、审单，并带上该规则的导单结果提示。
     * 空窗时不向群发任何消息。发文件失败返回「失败：…」，不消费 inbox，便于重试。
     */
    public String exportGroupWindowSilent(String openConversationId) {
        try {
            OrderInboxService.PeriodLoad period = orderImportService.previousPeriodOf(openConversationId);
            OrderImportService.GeneratedFiles generated = orderImportService.generateForGroupWindow(openConversationId);
            if (generated.batch().getLines().isEmpty()) {
                return "窗口内无订单";
            }
            String bizDate = OrderShipPeriod.tradeDate(period.range())
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
            String periodCode = period.range().code();
            String reportFail = deliverPeriodReports(generated, openConversationId, bizDate, periodCode);
            if (period.range().endExclusive().toLocalTime().equals(OrderShipPeriod.BUSINESS_DAY_EDGE)) {
                String businessDay = period.range().start().toLocalDate()
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
                persistDailyProductSummaryArtifacts(openConversationId, businessDay);
            }
            String summary = "已回群推送下载ERP、报单、审单";
            if (generated.hasBoutique() || generated.hasCold()) {
                Delivery delivery = deliverFiles(generated, "2", openConversationId, "", true);
                if (!delivery.ok()) {
                    return "失败：" + delivery.message();
                }
                if (StringUtils.hasText(delivery.message())) {
                    summary = delivery.message();
                }
            }
            if (StringUtils.hasText(reportFail)) {
                return "失败：" + reportFail;
            }
            sendExportGap(openConversationId, generated.batch());
            sendRuleHint(openConversationId);
            orderInboxService.markPeriodConsumed(openConversationId, period.range().start(), period.range().endExclusive());
            orderInboxService.markSuccess(openConversationId,
                    "period=" + periodCode
                            + ",lines=" + generated.batch().getLines().size()
                            + ",ok=" + generated.batch().importableCount());
            return summary;
        } catch (Exception ex) {
            log.warn("period group erp export failed cid={}: {}", openConversationId, ex.getMessage(), ex);
            return "失败：" + (ex.getMessage() == null ? "unknown" : ex.getMessage());
        }
    }

    /**
     * 下单群 @加单完毕：核对刚结束的上一段。当前时段新写的加单也算进这一段。
     * 只出上次加单完毕之后、到这次为止的加单，再回下载ERP、报单、审单。
     * 同一段（AJD 或 BJD）的交易编号接着上次的序号往后排。没有加单就说明没有。
     */
    public RobotReply replyAddonDone(String openConversationId) {
        OrderShipPeriod.Range period = orderInboxService.addonCommandPeriod(
                openConversationId, LocalDateTime.now(OrderPeriodExportScheduler.ZONE));
        String result = exportAddon(openConversationId, period);
        String which = addonPeriodName(period);
        if (result != null && result.startsWith("窗口内无加单")) {
            return RobotReply.text(which + "没有加单。");
        }
        if (result != null && result.startsWith("失败")) {
            return RobotReply.text(which + "加单资料发送失败：" + result.substring("失败：".length()));
        }
        return RobotReply.text("已发出" + which + "加单的下载ERP、报单、审单。");
    }

    /** 只点明这一段，避免和另一段加单混在一起。 */
    private static String addonPeriodName(OrderShipPeriod.Range period) {
        if (period == null || !StringUtils.hasText(period.code())) {
            return "这个时间段";
        }
        String code = period.code().trim();
        if ("B".equalsIgnoreCase(code)) {
            return "下午段";
        }
        if ("A".equalsIgnoreCase(code)) {
            return "上午段";
        }
        return code + "段";
    }

    /**
     * 只生成上次加单完毕到这次之间的加单，做成下载ERP、报单、审单。
     * 交易编号的序号按这一段（AJD 或 BJD，精品和冷鲜分开）接着往下排。
     * 没有加单时返回「窗口内无加单」，不往群里发消息。发出成功后才记住这次的时刻和序号。
     */
    public String exportAddon(String openConversationId, OrderShipPeriod.Range period) {
        if (!StringUtils.hasText(openConversationId) || period == null) {
            return "窗口内无加单";
        }
        try {
            OrderShipPeriod.Range numbered = orderInboxService.addonTradeRange(openConversationId, period);
            String addonCode = OrderShipPeriod.addonPeriodCode(numbered);
            java.time.LocalDate addonDate = OrderShipPeriod.addonTradeDate(numbered);
            String sliceKey = addonDate + "|" + addonCode;
            LocalDateTime now = LocalDateTime.now(OrderPeriodExportScheduler.ZONE);
            LocalDateTime closedAt = orderInboxService.addonClosedAt(openConversationId, sliceKey);
            OrderInboxService.PeriodLoad loaded = sliceAddon(
                    orderInboxService.loadPendingAddon(openConversationId, period),
                    closedAt, now, closedAt == null);
            if (loaded.texts().isEmpty()) {
                return "窗口内无加单";
            }
            int boutiqueSeq = orderImportService.peekAddonSeq(addonDate, addonCode);
            int coldSeq = orderImportService.peekAddonSeq(addonDate, coldAddonSeqCode(addonCode));
            OrderImportService.GeneratedFiles generated = orderImportService.generateFromWindow(
                    loaded.texts(), loaded.collectedAt(), addonCode, addonDate, boutiqueSeq, coldSeq);
            if (generated.batch().getLines().isEmpty()) {
                return "窗口内无加单";
            }
            String bizDate = addonDate.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
            String reportFail = deliverPeriodReports(generated, openConversationId, bizDate, addonCode);
            if (generated.hasBoutique() || generated.hasCold()) {
                Delivery delivery = deliverFiles(generated, "2", openConversationId, "", true);
                if (!delivery.ok()) {
                    return "失败：" + delivery.message();
                }
            }
            if (StringUtils.hasText(reportFail)) {
                return "失败：" + reportFail;
            }
            sendExportGap(openConversationId, generated.batch());
            rememberAddonSlice(openConversationId, addonDate, addonCode, sliceKey, now, closedAt, period,
                    generated.batch().getLines(), boutiqueSeq, coldSeq);
            return "已回群推送加单的下载ERP、报单、审单";
        } catch (Exception ex) {
            log.warn("addon export failed cid={}: {}", openConversationId, ex.getMessage(), ex);
            return "失败：" + (ex.getMessage() == null ? "unknown" : ex.getMessage());
        }
    }

    /** 只留下上次加单完毕之后、到这次时刻为止的加单。 */
    private static OrderInboxService.PeriodLoad sliceAddon(OrderInboxService.PeriodLoad loaded,
                                                           LocalDateTime afterExclusive,
                                                           LocalDateTime untilInclusive,
                                                           boolean includeUndated) {
        List<String> texts = new ArrayList<>();
        List<LocalDateTime> times = new ArrayList<>();
        List<String> source = loaded.texts() == null ? List.of() : loaded.texts();
        List<LocalDateTime> collected = loaded.collectedAt() == null ? List.of() : loaded.collectedAt();
        for (int i = 0; i < source.size(); i++) {
            LocalDateTime at = i < collected.size() ? collected.get(i) : null;
            if (!OrderAddonIntent.inAddonSlice(at, afterExclusive, untilInclusive, includeUndated)) {
                continue;
            }
            texts.add(source.get(i));
            times.add(at);
        }
        return new OrderInboxService.PeriodLoad(texts, loaded.range(), loaded.fileNote(), times);
    }

    private void rememberAddonSlice(String openConversationId, java.time.LocalDate addonDate, String addonCode,
                                    String sliceKey, LocalDateTime now, LocalDateTime closedAt,
                                    OrderShipPeriod.Range period, List<OrderLine> lines,
                                    int boutiqueSeq, int coldSeq) {
        List<OrderLine> boutique = new ArrayList<>();
        List<OrderLine> cold = new ArrayList<>();
        for (OrderLine line : lines) {
            if (line != null && line.getTradeNo() != null && line.getTradeNo().startsWith(OrderTradeNoService.COLD_PREFIX)) {
                cold.add(line);
            } else if (line != null) {
                boutique.add(line);
            }
        }
        String coldCode = coldAddonSeqCode(addonCode);
        int nextBoutique = OrderTradeNoService.nextAfter(boutique, boutiqueSeq);
        int nextCold = OrderTradeNoService.nextAfter(cold, coldSeq);
        if (nextBoutique > boutiqueSeq) {
            orderImportService.storeAddonSeq(addonDate, addonCode, nextBoutique);
        }
        if (nextCold > coldSeq) {
            orderImportService.storeAddonSeq(addonDate, coldCode, nextCold);
        }
        orderInboxService.markAddonClosed(openConversationId, sliceKey, now);
        orderInboxService.markAddonConsumed(openConversationId, period, closedAt, now);
    }

    /** 冷鲜加单序号和精品分开记。AJD 的冷鲜记成 AJDC，不超过序号表 8 位。 */
    private static String coldAddonSeqCode(String addonCode) {
        String code = addonCode == null ? "" : addonCode.trim();
        String cold = code + "C";
        return cold.length() <= 8 ? cold : cold.substring(0, 8);
    }

    /** 发货单单聊上一段订单。定时任务已停，只留给手动补推。 */
    public String exportPrivatePeriod(String conversationId, String staffId) {
        try {
            OrderImportService.GeneratedFiles generated = orderImportService.generateForPrivatePeriod(conversationId);
            if (generated.batch().getLines().isEmpty()) {
                return "窗口内无订单";
            }
            Delivery delivery = deliverFiles(generated, "1", conversationId, staffId, false);
            if (!delivery.ok()) {
                return "失败：" + delivery.message();
            }
            OrderInboxService.PeriodLoad period = orderImportService.previousPeriodOf(conversationId);
            orderInboxService.markPeriodConsumed(conversationId, period.range().start(), period.range().endExclusive());
            return delivery.message();
        } catch (Exception ex) {
            log.warn("period ship export failed cid={}: {}", conversationId, ex.getMessage(), ex);
            return "失败：" + (ex.getMessage() == null ? "unknown" : ex.getMessage());
        }
    }

    public RobotReply handleShipSheetBytes(RobotSessionService.Session session, byte[] bytes,
                                           String conversationType, String conversationId) {
        sessionService.clear(session.sessionKey());
        return RobotReply.text("2".equals(conversationType)
                ? "已记下发货单文件中的订单。"
                : "已记下发货单文件中的订单。补全后的文字可直接复制到下单群。");
    }

    /** 落库并回群发送这一段的报单、审单。返回发送失败说明，空串表示已发出。 */
    private String deliverPeriodReports(OrderImportService.GeneratedFiles generated,
                                        String openConversationId, String bizDate, String periodCode) {
        StringBuilder fail = new StringBuilder();
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (productSummaryService != null) {
            try {
                OrderProductSummaryService.Files product = productSummaryService.build(
                        generated.batch(), bizDate, periodCode);
                saveProductArtifacts(product, openConversationId, bizDate, periodCode);
                fail.append(sendPeriodFile(client, openConversationId, product.png(),
                        productSummaryService.pngFileName(product.sheet().periodLabel()), true));
                fail.append(sendPeriodFile(client, openConversationId, product.excel(),
                        productSummaryService.excelFileName(product.sheet().periodLabel()), false));
            } catch (Exception ex) {
                log.warn("period 报单 failed cid={}: {}", openConversationId, ex.getMessage());
                fail.append("报单：").append(ex.getMessage()).append('；');
            }
        }
        if (orderSnapshotService != null) {
            try {
                OrderSnapshotService.Files snap = orderSnapshotService.build(
                        generated.batch(), bizDate, periodCode);
                saveSnapshotArtifacts(snap, openConversationId, bizDate, periodCode);
                String pngName = orderSnapshotService.pngFileName(snap.sheet().periodLabel()).replace("订单快照", "审单");
                fail.append(sendPeriodFile(client, openConversationId, snap.png(), pngName, true));
            } catch (Exception ex) {
                log.warn("period 审单 failed cid={}: {}", openConversationId, ex.getMessage());
                fail.append("审单：").append(ex.getMessage()).append('；');
            }
        }
        return fail.toString().trim();
    }

    private void saveProductArtifacts(OrderProductSummaryService.Files product, String openConversationId,
                                      String bizDate, String periodCode) {
        if (structuredStoreService == null || product == null) {
            return;
        }
        String label = product.sheet().periodLabel();
        structuredStoreService.saveArtifact("PRODUCT_SUMMARY_XLSX", openConversationId, "",
                nullToEmpty(bizDate), nullToEmpty(periodCode),
                productSummaryService.excelFileName(label),
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                product.excel(), "ERP_DM");
        structuredStoreService.saveArtifact("PRODUCT_SNAPSHOT", openConversationId, "",
                nullToEmpty(bizDate), nullToEmpty(periodCode),
                productSummaryService.pngFileName(label),
                "image/png", product.png(), "ERP_DM");
    }

    private void saveSnapshotArtifacts(OrderSnapshotService.Files snap, String openConversationId,
                                       String bizDate, String periodCode) {
        if (structuredStoreService == null || snap == null) {
            return;
        }
        String label = snap.sheet().periodLabel();
        structuredStoreService.saveArtifact("ORDER_SNAPSHOT_XLSX", openConversationId, "",
                nullToEmpty(bizDate), nullToEmpty(periodCode),
                orderSnapshotService.excelFileName(label),
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                snap.excel(), "ERP_DM");
        structuredStoreService.saveArtifact("ORDER_SNAPSHOT", openConversationId, "",
                nullToEmpty(bizDate), nullToEmpty(periodCode),
                orderSnapshotService.pngFileName(label),
                "image/png", snap.png(), "ERP_DM");
    }

    private String sendPeriodFile(DingTalkCalendarClient client, String conversationId, byte[] bytes,
                                  String fileName, boolean image) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        if (client == null || !StringUtils.hasText(conversationId)) {
            return fileName + "：钉钉未配置；";
        }
        try {
            if (image && fileStorageService != null) {
                String url = fileStorageService.saveRobotViewPng(bytes);
                var sent = client.sendRobotGroupImage(conversationId, url);
                if (sent.success()) {
                    return "";
                }
            }
            Path dir = Files.createTempDirectory("period-report-");
            try {
                Path file = dir.resolve(fileName);
                Files.write(file, bytes);
                var sent = client.sendRobotGroupFile(conversationId, file, fileName);
                return sent.success() ? "" : fileName + "：" + sent.message() + "；";
            } finally {
                try {
                    Files.list(dir).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                            // best-effort
                        }
                    });
                    Files.deleteIfExists(dir);
                } catch (Exception ignored) {
                    // best-effort
                }
            }
        } catch (Exception ex) {
            return fileName + "：" + ex.getMessage() + "；";
        }
    }

    private void sendExportGap(String openConversationId, OrderBatch batch) {
        if (dingTalkCalendarClient == null || batch == null) {
            return;
        }
        String text = OrderImportService.exportGapText(batch);
        if (!StringUtils.hasText(text)) {
            return;
        }
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null) {
            return;
        }
        var sent = client.sendRobotGroupMarkdown(openConversationId, "未导出的订单", text);
        if (!sent.success()) {
            log.warn("period export gap send failed cid={}: {}", openConversationId, sent.message());
        }
    }

    private void sendRuleHint(String openConversationId) {
        if (orderImportConfigService == null || dingTalkCalendarClient == null) {
            return;
        }
        String hint = orderImportConfigService.resolveResultHint(openConversationId);
        if (!StringUtils.hasText(hint)) {
            return;
        }
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null) {
            return;
        }
        var sent = client.sendRobotGroupMarkdown(openConversationId, "导单结果提示", hint);
        if (!sent.success()) {
            log.warn("period hint send failed cid={}: {}", openConversationId, sent.message());
        }
    }

    /**
     * 同步刷新业务日一天汇总（D 14:00～次日 14:00 = B 下午 + A 上午；只落库，群里发的是刚结束的那一段）。
     * {@code bizDate} 取时段起点日期（A/B 的 start 日），即业务日 D。
     */
    private void persistDailyProductSummaryArtifacts(String openConversationId, String bizDate) {
        if (productSummaryService == null || structuredStoreService == null || orderImportService == null) {
            return;
        }
        try {
            java.time.LocalDate day = java.time.LocalDate.parse(bizDate);
            OrderImportService.GeneratedFiles dayFiles =
                    orderImportService.generateForGroupDay(openConversationId, day);
            if (dayFiles.batch().getLines().isEmpty()) {
                return;
            }
            OrderProductSummaryService.Files product = productSummaryService.buildDaily(dayFiles.batch(), bizDate);
            String label = product.sheet().periodLabel();
            structuredStoreService.saveArtifact("PRODUCT_SUMMARY_XLSX", openConversationId, "",
                    nullToEmpty(bizDate), "DAY",
                    productSummaryService.excelFileName(label),
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    product.excel(), "ERP_DM");
            structuredStoreService.saveArtifact("PRODUCT_SNAPSHOT", openConversationId, "",
                    nullToEmpty(bizDate), "DAY",
                    productSummaryService.pngFileName(label),
                    "image/png", product.png(), "ERP_DM");
        } catch (Exception ex) {
            log.warn("persist daily product summary failed cid={}: {}", openConversationId, ex.getMessage());
        }
    }

    private record Delivery(boolean ok, String message) {
    }

    private Delivery deliverFiles(OrderImportService.GeneratedFiles generated,
                                  String conversationType, String conversationId, String staffId,
                                  boolean group) throws Exception {
        if (erpFileStore != null && StringUtils.hasText(conversationId) && group) {
            erpFileStore.save(conversationId,
                    generated.hasBoutique() ? generated.boutiqueErp() : null,
                    generated.hasCold() ? generated.coldErp() : null);
        }
        String stamp = LocalDateTime.now().format(FILE_TS);
        Path dir = Files.createTempDirectory("robot-order-");
        List<Path> paths = new ArrayList<>();
        String summary = generated.summaryMarkdown() == null ? "" : generated.summaryMarkdown().trim();
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        StringBuilder fail = new StringBuilder();
        if (group) {
            Path boutique = null;
            Path cold = null;
            if (generated.hasBoutique()) {
                boutique = dir.resolve("ERP-精品门店订单导入表格.xls");
                Files.write(boutique, generated.boutiqueErp());
                paths.add(boutique);
            }
            if (generated.hasCold()) {
                cold = dir.resolve("ERP-冷鲜顺丰导入表格.xls");
                Files.write(cold, generated.coldErp());
                paths.add(cold);
            }
            if (client != null && StringUtils.hasText(conversationId)) {
                if (boutique != null) {
                    var sent = client.sendRobotGroupFile(conversationId, boutique, "ERP-精品门店订单导入表格.xls");
                    if (!sent.success()) {
                        fail.append(" 精品门店导入表=").append(sent.message()).append("；");
                    }
                }
                if (cold != null) {
                    var sent = client.sendRobotGroupFile(conversationId, cold, "ERP-冷鲜顺丰导入表格.xls");
                    if (!sent.success()) {
                        fail.append(" 冷鲜顺丰导入表=").append(sent.message()).append("；");
                    }
                }
            } else {
                fail.append(" 当前未配置钉钉群发。");
            }
        } else {
            Path ship = dir.resolve("ship-" + stamp + ".xlsx");
            Files.write(ship, generated.shipSheet());
            paths.add(ship);
            if (client != null && StringUtils.hasText(staffId)) {
                var sent = client.sendRobotPrivateFile(staffId, ship, "发货单-" + stamp + ".xlsx");
                if (!sent.success()) {
                    fail.append(" 发货单=").append(sent.message()).append("；");
                }
            } else {
                fail.append(" 当前未配置钉钉单聊发文件。");
            }
        }
        boolean ok = fail.isEmpty();
        if (!ok) {
            String prefix = group ? "### 生成导入文件需处理\n\n" : "### 生成发货单需处理\n\n";
            summary = (StringUtils.hasText(summary) ? summary + "\n\n" : prefix)
                    + "**文件发送失败：**" + fail + " 请检查机器人发文件权限。";
        }
        for (Path p : paths) {
            try {
                Files.deleteIfExists(p);
            } catch (Exception ignored) {
                // best-effort
            }
        }
        try {
            Files.deleteIfExists(dir);
        } catch (Exception ignored) {
            // best-effort
        }
        return new Delivery(ok, summary == null ? "" : summary);
    }

    /**
     * 发货单单聊：图片、文字、Excel、Word 都先识别。缺必要字段就追问。
     * 散客正文齐了只回可复制文字。表格、清单这类大客户齐了才出发货单文件和确认图。
     * 返回 empty 表示这句话不是在收单（例如帮助、或空闲时的「生成发货单」汇总）。
     */
    public Optional<String> tryShipIntake(String conversationId, String staffId, String caption, String raw,
                                          byte[] spreadsheet, String fileError) {
        if (!StringUtils.hasText(conversationId)) {
            return Optional.empty();
        }
        String said = caption == null ? "" : caption.trim();
        boolean cancel = stopCollecting(said);
        boolean help = OrderErpAssistRobotHandler.isCapabilityQuestion(said);
        boolean trigger = isTriggerOnly(said);
        RobotSessionService.Session peeked = sessionService.peek("1", conversationId, staffId);
        boolean waiting = peeked != null
                && RobotProductRules.STATE_WAIT_SHIP_DRAFT.equals(peeked.state());
        boolean fileBacked = StringUtils.hasText(raw) || (spreadsheet != null && spreadsheet.length > 0);
        if (help) {
            return Optional.empty();
        }
        if (cancel) {
            if (!waiting) {
                return Optional.empty();
            }
            sessionService.clear(peeked.sessionKey());
            return Optional.of("这张单已作废。要重新做，直接把订单再发一次。");
        }
        if (!waiting && trigger && !fileBacked) {
            return Optional.empty();
        }
        if (!waiting && !fileBacked && !StringUtils.hasText(said) && StringUtils.hasText(fileError)) {
            return Optional.of(fileError);
        }
        if (!waiting && !fileBacked && (!StringUtils.hasText(said) || chitChat(said))) {
            return Optional.empty();
        }
        if (!waiting && !fileBacked && slotFillOnly(said)
                && !shipDraftService.opensNewDraft(said, null)) {
            return Optional.of("上一张发货单不在了，请把订单再发一次。");
        }
        RobotSessionService.Session session = waiting ? peeked : sessionService.getOrCreate("1", conversationId, staffId);
        if (waiting) {
            sessionService.touch(session.sessionKey());
        }
        waiting = RobotProductRules.STATE_WAIT_SHIP_DRAFT.equals(session.state());
        OrderShipDraftService.Draft draft = waiting ? loadDraft(session) : new OrderShipDraftService.Draft();
        String incoming = combineShipRaw(raw, trigger ? "" : said);
        boolean hasInput = StringUtils.hasText(incoming) || (spreadsheet != null && spreadsheet.length > 0);
        try {
            OrderShipDraftService.Result result = shipDraftService.accept(
                    draft, incoming, spreadsheet, waiting && hasInput);
            if (!result.ready()) {
                saveDraft(session, result.draft());
                String ask = OrderShipDraftService.askText(result.missing());
                boolean retailAsk = shipDraftService.readyRetailOrder(
                        result.draft(), incoming, spreadsheet, waiting && hasInput);
                String reply = missingInfoReply(retailAsk, result.copyText(), ask);
                if (StringUtils.hasText(fileError) && !hasInput) {
                    reply = fileError + "\n" + reply;
                }
                rememberTurn(session.sessionKey(), said.isEmpty() ? "[文件]" : said, reply);
                return Optional.of(reply);
            }
            boolean retail = shipDraftService.readyRetailOrder(
                    result.draft(), incoming, spreadsheet, waiting && hasInput);
            if (retail) {
                if (StringUtils.hasText(result.copyText())) {
                    orderInboxService.collect(conversationId, staffId, result.copyText());
                    structuredStoreService.saveRawAndLines("SHIP", "ship_dm", "1",
                            conversationId, staffId, "", "TEXT", "", result.copyText(), true);
                }
                sessionService.clear(session.sessionKey());
                String copy = OrderShipDraftService.retailReply(result.copyText());
                rememberTurn(session.sessionKey(), said.isEmpty() ? "[文件]" : said, copy);
                return Optional.of(copy);
            }
            String failure = sendShipFileAndImage(staffId, result.excel(), result.png());
            if (StringUtils.hasText(failure)) {
                saveDraft(session, result.draft());
                String retry = withCompletedOrder(result.copyText(),
                        "发货单已经齐了，但文件没发出去：" + failure + "回复「生成发货单」再发一次。");
                rememberTurn(session.sessionKey(), said.isEmpty() ? "[文件]" : said, retry);
                return Optional.of(retry);
            }
            if (StringUtils.hasText(result.copyText())) {
                orderInboxService.collect(conversationId, staffId, result.copyText());
                structuredStoreService.saveRawAndLines("SHIP", "ship_dm", "1",
                        conversationId, staffId, "", "TEXT", "", result.copyText(), true);
            }
            sessionService.clear(session.sessionKey());
            String done = withCompletedOrder(result.copyText(),
                    "发货单已生成。确认图可以直接看。Excel 是标准发货单，可以发到下单群，ERP 订单助手也能识别。");
            rememberTurn(session.sessionKey(), said.isEmpty() ? "[文件]" : said, done);
            return Optional.of(done);
        } catch (Exception ex) {
            log.warn("ship draft intake failed: {}", ex.getMessage());
            return Optional.of("这张发货单没生成：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    /**
     * 散客还缺字段时，把补全后的订单一起回给业务，方便核对地址。
     * 大客户收集缺项时只问当前这一项，不把名单里每一单都回出去。
     */
    static String missingInfoReply(boolean retail, String copyText, String ask) {
        if (retail) {
            return withCompletedOrder(copyText, ask);
        }
        return ask == null ? "" : ask.trim();
    }

    /** 地址补全已经写进 copyText。散客还缺别的字段时，先把补全后的订单还给用户，再追问。 */
    private static String withCompletedOrder(String copyText, String ask) {
        String body = copyText == null ? "" : copyText.trim();
        String question = ask == null ? "" : ask.trim();
        if (!StringUtils.hasText(body)) {
            return question;
        }
        if (!StringUtils.hasText(question)) {
            return body;
        }
        return body + "\n\n" + question;
    }

    static boolean stopCollecting(String said) {
        String s = said == null ? "" : said.replaceAll("\\s+", "");
        return "终止收集".equals(s) || "取消".equals(s) || "算了".equals(s) || "不用了".equals(s);
    }

    private static boolean slotFillOnly(String said) {
        if (!StringUtils.hasText(said)) {
            return false;
        }
        if (said.contains("发货人") || said.contains("发件人") || said.contains("寄件人")
                || said.contains("积分到") || said.contains("会员")
                || said.contains("营业员") || said.contains("销售员")) {
            return true;
        }
        String compact = said.replaceAll("\\s+", "");
        return compact.matches("销售[:：]?[\\u4e00-\\u9fa5A-Za-z]{2,8}")
                && !compact.matches(".*[羊牛肉礼盒件].*");
    }

    private static boolean chitChat(String said) {
        String s = said == null ? "" : said.replaceAll("\\s+", "").toLowerCase();
        return s.equals("你好") || s.equals("您好") || s.equals("在吗") || s.equals("在么")
                || s.equals("好的") || s.equals("谢谢") || s.equals("嗯") || s.equals("哦")
                || s.equals("ok") || s.equals("hi") || s.equals("hello") || s.equals("哈喽");
    }

    private static String combineShipRaw(String raw, String said) {
        String file = raw == null ? "" : raw.trim();
        String talk = said == null ? "" : said.trim();
        if (!StringUtils.hasText(talk)) {
            return file;
        }
        if (!StringUtils.hasText(file) || file.contains(talk)) {
            return StringUtils.hasText(file) ? file : talk;
        }
        return file + "\n" + talk;
    }

    private void saveDraft(RobotSessionService.Session session, OrderShipDraftService.Draft draft) throws Exception {
        for (OrderLine line : draft.getBatch().getLines()) {
            line.setDisplayInfoRemark("");
        }
        Map<String, Object> slots = session.slots() == null ? new HashMap<>() : new HashMap<>(session.slots());
        slots.put(RobotProductRules.SLOT_SHIP_DRAFT, objectMapper.writeValueAsString(draft));
        sessionService.save(session.sessionKey(), RobotProductRules.STATE_WAIT_SHIP_DRAFT,
                RobotProductRules.INTENT_ORDER_IMPORT, slots);
    }

    private OrderShipDraftService.Draft loadDraft(RobotSessionService.Session session) {
        if (session == null || session.slots() == null) {
            return new OrderShipDraftService.Draft();
        }
        Object raw = session.slots().get(RobotProductRules.SLOT_SHIP_DRAFT);
        if (raw == null || !StringUtils.hasText(String.valueOf(raw))) {
            return new OrderShipDraftService.Draft();
        }
        try {
            OrderShipDraftService.Draft draft = objectMapper.readValue(String.valueOf(raw),
                    OrderShipDraftService.Draft.class);
            return draft == null ? new OrderShipDraftService.Draft() : draft;
        } catch (Exception ex) {
            log.warn("load ship draft failed: {}", ex.getMessage());
            return new OrderShipDraftService.Draft();
        }
    }

    private void rememberTurn(String sessionKey, String user, String assistant) {
        sessionService.appendTurn(sessionKey, "user", user, RobotProductRules.INTENT_ORDER_IMPORT);
        sessionService.appendTurn(sessionKey, "assistant", assistant, RobotProductRules.INTENT_ORDER_IMPORT);
    }

    private String sendShipFileAndImage(String staffId, byte[] excel, byte[] png) {
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null || !StringUtils.hasText(staffId)) {
            return "钉钉未配置，发货单文件和截图发不出去。";
        }
        StringBuilder fail = new StringBuilder();
        try {
            String url = fileStorageService.saveRobotViewPng(png);
            var image = client.sendRobotPrivateImage(staffId, url);
            if (!image.success()) {
                fail.append("截图发送失败：").append(image.message()).append("；");
            }
        } catch (Exception ex) {
            fail.append("截图发送失败：").append(ex.getMessage() == null ? "请稍后重试" : ex.getMessage()).append("；");
        }
        Path dir = null;
        try {
            dir = Files.createTempDirectory("ship-standard-");
            String name = "发货单-" + FILE_TS.format(LocalDateTime.now()) + ".xlsx";
            Path file = dir.resolve(name);
            Files.write(file, excel);
            var sent = client.sendRobotPrivateFile(staffId, file, name);
            if (!sent.success()) {
                fail.append("发货单发送失败：").append(sent.message()).append("；");
            }
        } catch (Exception ex) {
            fail.append("发货单发送失败：").append(ex.getMessage() == null ? "请稍后重试" : ex.getMessage()).append("；");
        } finally {
            if (dir != null) {
                try {
                    Files.list(dir).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                            // best-effort
                        }
                    });
                    Files.deleteIfExists(dir);
                } catch (Exception ignored) {
                    // best-effort
                }
            }
        }
        return fail.toString();
    }

    /**
     * 发货单单聊收到 Excel：回补全后的表（标黄 + 信息备注）和一张可直接查看的竖屏图。
     * 返回 null 表示这不是能回写的订单表，调用方继续走文字补全。
     */
    public SheetReply deliverCompletedSheet(String staffId, byte[] bytes, String originalName) {
        OrderShipExcelReply.Completed completed;
        try {
            completed = shipExcelReply.complete(bytes);
        } catch (Exception ex) {
            log.warn("complete ship excel failed: {}", ex.getMessage());
            return null;
        }
        if (completed == null) {
            return null;
        }
        String orderText = OrderImportService.formatCopyText(completed.batch());
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        StringBuilder fail = new StringBuilder();
        if (client == null || !StringUtils.hasText(staffId)) {
            fail.append("钉钉未配置，补全后的图片和 Excel 发不出去。");
        } else {
            try {
                String url = fileStorageService.saveRobotViewPng(completed.png());
                var image = client.sendRobotPrivateImage(staffId, url);
                if (!image.success()) {
                    fail.append("竖屏图发送失败：").append(image.message()).append("；");
                }
            } catch (Exception ex) {
                fail.append("竖屏图发送失败：").append(ex.getMessage() == null ? "请稍后重试" : ex.getMessage()).append("；");
            }
            Path dir = null;
            try {
                dir = Files.createTempDirectory("ship-completed-");
                String name = "补全发货单-" + FILE_TS.format(LocalDateTime.now()) + ".xlsx";
                Path file = dir.resolve(name);
                Files.write(file, completed.excel());
                var sent = client.sendRobotPrivateFile(staffId, file, name);
                if (!sent.success()) {
                    fail.append("Excel 发送失败：").append(sent.message()).append("；");
                }
            } catch (Exception ex) {
                fail.append("Excel 发送失败：").append(ex.getMessage() == null ? "请稍后重试" : ex.getMessage()).append("；");
            } finally {
                if (dir != null) {
                    try {
                        Files.list(dir).forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (Exception ignored) {
                                // best-effort
                            }
                        });
                        Files.deleteIfExists(dir);
                    } catch (Exception ignored) {
                        // best-effort
                    }
                }
            }
        }
        StringBuilder message = new StringBuilder();
        if (completed.filledRows() == 0 && completed.blockedRows() == 0) {
            message.append("表格里的产品和地址已经是完整的，没有需要补的行。");
        } else {
            message.append("已补全产品和地址。标黄的是改过的行，最后一列「信息备注」写了补了什么。");
            if (completed.filledRows() > 0) {
                message.append("补了 ").append(completed.filledRows()).append(" 行。");
            }
            if (completed.blockedRows() > 0) {
                message.append("还有 ").append(completed.blockedRows()).append(" 行地址补不全，原因在信息备注里。");
            }
        }
        message.append("竖屏图可直接查看，Excel 也发到本单聊。");
        if (!fail.isEmpty()) {
            message.append("\n").append(fail);
        }
        return new SheetReply(orderText, message.toString());
    }

    public record SheetReply(String orderText, String message) {
    }

    public static boolean isTriggerOnly(String t) {
        if (!StringUtils.hasText(t)) {
            return false;
        }
        String s = t.replaceAll("\\s+", "");
        return s.equals("生成发货单") || s.equals("发货单") || s.equals("导单")
                || s.equals("导入订单") || s.equals("生成导入表") || s.equals("生成导入文件")
                || s.equals("生成ERP导入表") || s.equals("生成ERP") || s.equals("出导入文件")
                || s.equals("重新生成") || s.equals("订单导入") || s.equals("导单帮我");
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s.trim();
    }
}
