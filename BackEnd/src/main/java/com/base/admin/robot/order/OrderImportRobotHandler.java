package com.base.admin.robot.order;

import com.base.admin.robot.RobotProductRules;
import com.base.admin.robot.RobotReply;
import com.base.admin.robot.RobotSessionService;
import com.base.admin.service.DingTalkCalendarClient;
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
            if (StringUtils.hasText(conversationId)) {
                orderInboxService.collect(conversationId, staffId, t);
            }
            return RobotReply.text(shipChat
                    ? "已记下本条。生成发货单请发送「生成发货单」。"
                    : "已记下本条订单。");
        }

        boolean export = "export".equals(utteranceType) || isTriggerOnly(t) || "prompt".equals(utteranceType);
        if (!export) {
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
                orderInboxService.collect(conversationId, staffId, t);
                sessionService.clear(session.sessionKey());
                if (correction) {
                    return RobotReply.text(reply);
                }
                return RobotReply.text(shipChat ? "已记下本条。生成发货单请发送「生成发货单」。" : "已记下本条订单。");
            }
            return RobotReply.text(shipChat
                    ? "请发送已确认的订单。生成发货单请发送「生成发货单」。"
                    : "请把已确认的订单文字或发货单文件发到群里并 @我。生成导入文件请 @我 发送「生成导入文件」。");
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
            OrderImportService.GeneratedFiles generated = shipChat
                    ? orderImportService.generateForPrivatePeriod(conversationId)
                    : orderImportService.generateForGroupWindow(conversationId);
            if (generated.batch().getLines().isEmpty()) {
                sessionService.clear(session.sessionKey());
                String detail = generated.summaryMarkdown();
                if (shipChat) {
                    return RobotReply.text(StringUtils.hasText(detail)
                            ? detail
                            : "上个时间段内没有已记录的订单。");
                }
                if (StringUtils.hasText(detail) && (detail.contains("拉取") || detail.contains("dws")
                        || detail.contains("失败") || detail.contains("异常") || detail.contains("超时"))) {
                    return RobotReply.text("汇总窗口内未识别到订单。\n" + detail);
                }
                return RobotReply.text("汇总窗口内未识别到订单（上次生成成功 → 现在；从未成功则从会话开始时间起）。"
                        + (StringUtils.hasText(detail) ? "\n" + detail : ""));
            }
            String summary = deliverFiles(generated, conversationType, conversationId, staffId, !shipChat);
            if (shipChat) {
                OrderInboxService.PeriodLoad period = orderImportService.previousPeriodOf(conversationId);
                orderInboxService.markPeriodConsumed(conversationId, period.range().start(), period.range().endExclusive());
            } else {
                orderInboxService.markSuccess(conversationId,
                        "lines=" + generated.batch().getLines().size()
                                + ",ok=" + generated.batch().importableCount());
            }
            sessionService.clear(session.sessionKey());
            return RobotReply.text(summary == null ? "" : summary);
        } catch (Exception ex) {
            log.warn("order import failed: {}", ex.getMessage(), ex);
            return RobotReply.text((shipChat ? "生成发货单失败：" : "生成导入文件失败：")
                    + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    /** 每日定时：采集上次生成成功到此刻之间的已确认订单，生成导入文件发到群里。 */
    public String exportGroupWindow(String openConversationId) {
        try {
            OrderImportService.GeneratedFiles generated = orderImportService.generateForGroupWindow(openConversationId);
            if (generated.batch().getLines().isEmpty()) {
                return "窗口内无订单";
            }
            String summary = deliverFiles(generated, "2", openConversationId, "", true);
            orderInboxService.markSuccess(openConversationId,
                    "daily lines=" + generated.batch().getLines().size());
            return summary;
        } catch (Exception ex) {
            log.warn("daily order export failed cid={}: {}", openConversationId, ex.getMessage(), ex);
            return "失败：" + (ex.getMessage() == null ? "unknown" : ex.getMessage());
        }
    }

    public RobotReply handleShipSheetBytes(RobotSessionService.Session session, byte[] bytes,
                                           String conversationType, String conversationId) {
        sessionService.clear(session.sessionKey());
        return RobotReply.text("2".equals(conversationType)
                ? "已记下发货单文件中的订单。"
                : "已记下发货单文件中的订单。生成发货单请发送「生成发货单」。");
    }

    private String deliverFiles(OrderImportService.GeneratedFiles generated,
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
        if (!fail.isEmpty()) {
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
        return summary;
    }

    static boolean isTriggerOnly(String t) {
        if (!StringUtils.hasText(t)) {
            return false;
        }
        String s = t.replaceAll("\\s+", "");
        return s.equals("生成发货单") || s.equals("发货单") || s.equals("导单")
                || s.equals("导入订单") || s.equals("生成导入表") || s.equals("生成导入文件")
                || s.equals("生成ERP导入表") || s.equals("生成ERP") || s.equals("出导入文件")
                || s.equals("重新生成") || s.equals("订单导入") || s.equals("导单帮我");
    }
}
