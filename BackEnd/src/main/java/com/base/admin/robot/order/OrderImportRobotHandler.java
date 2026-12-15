package com.base.admin.robot.order;

import com.base.admin.robot.RobotProductRules;
import com.base.admin.robot.RobotReply;
import com.base.admin.robot.RobotSessionService;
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
import java.util.List;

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
                我是发货单机器人，只在单聊使用。

                【能做什么】
                1）补全订单 — 发订单文字 / 截图，回可复制正文；发 Excel 则回补全后的 Excel 和可直接查看的竖屏图
                2）生成发货单 — 默认汇总当前时段已记下的订单；当前没有则用上一段。只出发货单 Excel
                3）时段自动推送 — A（14:00–20:00）、B（20:00–次日14:00）到点后，把上一段发货单推给你

                【建议怎么用】
                · 先把确认好的订单发过来（可多笔），核对补全后的文字
                · 需要表格时发「生成发货单」
                · 改地址/收件人/产品等，直接说改哪一项即可
                · 补全后的文字可复制到下单群；群里 @小灵通收录，A/B 时段再出 ERP 导入表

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

    /**
     * 时段任务：群内仅推送 ERP 文件；产品汇总只落库供 ERP 助手单聊按需取用，不回群、不私聊推送。
     * 空窗时不向群发任何消息。发文件失败返回「失败：…」，不消费 inbox，便于重试。
     */
    public String exportGroupWindowSilent(String openConversationId) {
        try {
            OrderInboxService.PeriodLoad period = orderImportService.previousPeriodOf(openConversationId);
            OrderImportService.GeneratedFiles generated = orderImportService.generateForGroupWindow(openConversationId);
            if (generated.batch().getLines().isEmpty()) {
                return "窗口内无订单";
            }
            String bizDate = period.range().start().toLocalDate()
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
            String periodCode = period.range().code();
            persistProductSummaryArtifacts(generated, openConversationId, bizDate, periodCode);
            // 仅 B 段结束（业务日闭合）时落 DAY，避免 20:00 只有 A 的半成品挡住「一天汇总」
            if ("B".equalsIgnoreCase(periodCode)) {
                persistDailyProductSummaryArtifacts(openConversationId, bizDate);
            }
            persistOrderSnapshotArtifacts(generated, openConversationId, bizDate, periodCode);
            if (!generated.hasBoutique() && !generated.hasCold()) {
                return "窗口内无订单";
            }
            Delivery delivery = deliverFiles(generated, "2", openConversationId, "", true);
            if (!delivery.ok()) {
                return "失败：" + delivery.message();
            }
            orderInboxService.markPeriodConsumed(openConversationId, period.range().start(), period.range().endExclusive());
            orderInboxService.markSuccess(openConversationId,
                    "period=" + periodCode
                            + ",lines=" + generated.batch().getLines().size()
                            + ",ok=" + generated.batch().importableCount());
            return delivery.message();
        } catch (Exception ex) {
            log.warn("period group erp export failed cid={}: {}", openConversationId, ex.getMessage(), ex);
            return "失败：" + (ex.getMessage() == null ? "unknown" : ex.getMessage());
        }
    }

    /** 时段任务：发货单单聊上一段订单推给归属员工。发文件失败不消费，可重试。 */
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

    /** 产品汇总只落库，供 ERP 助手单聊下载；绝不发到下单群。 */
    private void persistProductSummaryArtifacts(OrderImportService.GeneratedFiles generated,
                                                String openConversationId, String bizDate, String periodCode) {
        if (productSummaryService == null || structuredStoreService == null || generated == null) {
            return;
        }
        try {
            OrderProductSummaryService.Files product = productSummaryService.build(
                    generated.batch(), bizDate, periodCode);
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
        } catch (Exception ex) {
            log.warn("persist product summary failed cid={}: {}", openConversationId, ex.getMessage());
        }
    }

    /** 订单快照只落库，供 ERP 助手单聊下载；绝不发到下单群。 */
    private void persistOrderSnapshotArtifacts(OrderImportService.GeneratedFiles generated,
                                               String openConversationId, String bizDate, String periodCode) {
        if (orderSnapshotService == null || structuredStoreService == null || generated == null) {
            return;
        }
        try {
            OrderSnapshotService.Files snap = orderSnapshotService.build(
                    generated.batch(), bizDate, periodCode);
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
        } catch (Exception ex) {
            log.warn("persist order snapshot failed cid={}: {}", openConversationId, ex.getMessage());
        }
    }

    /**
     * 同步刷新业务日一天汇总（D 14:00～次日 14:00 = A 下午 + B 上午；仍只落库，不回群）。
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
