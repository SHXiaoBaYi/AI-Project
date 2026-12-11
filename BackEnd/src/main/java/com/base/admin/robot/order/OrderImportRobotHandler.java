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

    public RobotReply handle(RobotSessionService.Session session, String text, String utteranceType,
                             String conversationType, String conversationId, String staffId,
                             String sessionWebhook) {
        String t = text == null ? "" : text.trim();
        if ("cancel".equals(utteranceType) || "取消".equals(t) || "算了".equals(t)) {
            sessionService.clear(session.sessionKey());
            return RobotReply.text("已退出生成发货单。");
        }

        // 兼容旧 WAIT_ORDER：若用户直接贴了订单，改为收录而非立刻出表
        if (RobotProductRules.STATE_WAIT_ORDER.equals(session.state())
                && orderImportService.looksLikeOrderText(t)) {
            sessionService.clear(session.sessionKey());
            if (StringUtils.hasText(conversationId)) {
                orderInboxService.collect(conversationId, staffId, t);
            }
            return RobotReply.text("已记下本条。请 @我 发送订单；出表请 @我 发送「生成发货单」。");
        }

        if (!"export".equals(utteranceType) && !isTriggerOnly(t) && !"prompt".equals(utteranceType)) {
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
                return RobotReply.text("已记下本条。出表请 @我 发送「生成发货单」。");
            }
            return RobotReply.text("粘贴订单请 @我。出表请 @我 发送「生成发货单」。核对发货单后，请 @我 发送「已核对发货单」。");
        }

        if (!StringUtils.hasText(conversationId)) {
            return RobotReply.text("无法识别会话，请在下单群内 @我 发送「生成发货单」。");
        }

        try {
            // 若当前消息除触发词外还带订单正文，先收录再汇总
            if (orderImportService.looksLikeOrderText(t) && !isTriggerOnly(t)) {
                orderInboxService.collect(conversationId, staffId, t);
            }

            OrderImportService.GeneratedFiles generated = orderImportService.generateForGroupWindow(conversationId);
            if (generated.batch().getLines().isEmpty()) {
                sessionService.clear(session.sessionKey());
                String detail = generated.summaryMarkdown();
                if (StringUtils.hasText(detail) && (detail.contains("拉取") || detail.contains("dws")
                        || detail.contains("失败") || detail.contains("异常") || detail.contains("超时"))) {
                    return RobotReply.text("汇总窗口内未识别到订单。\n" + detail);
                }
                return RobotReply.text("汇总窗口内未识别到订单（上次生成发货单成功 → 现在；从未成功则从机器人进群时间起）。"
                        + (StringUtils.hasText(detail) ? "\n" + detail : ""));
            }

            String summary = withCheckHint(deliverFiles(generated, conversationType, conversationId), generated);
            orderInboxService.markSuccess(conversationId,
                    "lines=" + generated.batch().getLines().size()
                            + ",ok=" + generated.batch().importableCount());
            sessionService.clear(session.sessionKey());
            return RobotReply.text(summary == null ? "" : summary);
        } catch (Exception ex) {
            log.warn("order import failed: {}", ex.getMessage(), ex);
            return RobotReply.text("生成发货单失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    /** 每日定时：采集上次生成成功到此刻之间全部 @ 机器人订单，去重并套用修改后出表。 */
    public String exportGroupWindow(String openConversationId) {
        try {
            OrderImportService.GeneratedFiles generated = orderImportService.generateForGroupWindow(openConversationId);
            if (generated.batch().getLines().isEmpty()) {
                return "窗口内无订单";
            }
            String summary = deliverFiles(generated, "2", openConversationId);
            summary = withCheckHint(summary, generated);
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
        try {
            OrderImportService.GeneratedFiles generated = orderImportService.generateFromShipSheet(bytes);
            String summary = withCheckHint(deliverFiles(generated, conversationType, conversationId), generated);
            if (StringUtils.hasText(conversationId) && !generated.batch().getLines().isEmpty()) {
                orderInboxService.markSuccess(conversationId, "ship-sheet upload");
            }
            sessionService.clear(session.sessionKey());
            return RobotReply.text(summary);
        } catch (Exception ex) {
            log.warn("order ship sheet import failed: {}", ex.getMessage(), ex);
            return RobotReply.text("发货单解析失败：" + (ex.getMessage() == null ? "请检查模板" : ex.getMessage()));
        }
    }

    private static String withCheckHint(String summary, OrderImportService.GeneratedFiles generated) {
        if (generated == null || generated.batch() == null || generated.batch().getLines().isEmpty()) {
            return summary == null ? "" : summary;
        }
        String hint = "发货单核对无误后，请 @我 发送「已核对发货单」。"
                + "将按 ERP-精品门店订单导入表格.xls"
                + (generated.hasCold() ? " 和 ERP-冷鲜顺丰导入表格.xls" : "")
                + " 里的数据写入企得宝。";
        if (!StringUtils.hasText(summary)) {
            return hint;
        }
        return summary.trim() + "\n\n" + hint;
    }

    private String deliverFiles(OrderImportService.GeneratedFiles generated,
                                String conversationType, String conversationId) throws Exception {
        if (erpFileStore != null && StringUtils.hasText(conversationId)) {
            erpFileStore.save(conversationId,
                    generated.hasBoutique() ? generated.boutiqueErp() : null,
                    generated.hasCold() ? generated.coldErp() : null);
        }
        String stamp = LocalDateTime.now().format(FILE_TS);
        Path dir = Files.createTempDirectory("robot-order-");
        List<Path> paths = new ArrayList<>();
        Path ship = dir.resolve("ship-" + stamp + ".xlsx");
        Files.write(ship, generated.shipSheet());
        paths.add(ship);

        Path boutique = null;
        Path cold = null;
        if (generated.hasBoutique()) {
            boutique = dir.resolve("erp-boutique-" + stamp + ".xls");
            Files.write(boutique, generated.boutiqueErp());
            paths.add(boutique);
        }
        if (generated.hasCold()) {
            cold = dir.resolve("erp-cold-sf-" + stamp + ".xls");
            Files.write(cold, generated.coldErp());
            paths.add(cold);
        }

        String summary = generated.summaryMarkdown() == null ? "" : generated.summaryMarkdown().trim();
        boolean group = "2".equals(conversationType);
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (group && client != null && StringUtils.hasText(conversationId)) {
            var shipSend = client.sendRobotGroupFile(conversationId, ship, "发货单-" + stamp + ".xlsx");
            DingTalkCalendarClient.NoticeCall boutiqueSend = null;
            DingTalkCalendarClient.NoticeCall coldSend = null;
            if (boutique != null) {
                boutiqueSend = client.sendRobotGroupFile(conversationId, boutique, "ERP精品导入-" + stamp + ".xls");
            }
            if (cold != null) {
                coldSend = client.sendRobotGroupFile(conversationId, cold, "ERP冷鲜顺丰导入-" + stamp + ".xls");
            }
            boolean fileFail = !shipSend.success()
                    || (boutiqueSend != null && !boutiqueSend.success())
                    || (coldSend != null && !coldSend.success());
            if (fileFail) {
                StringBuilder extra = new StringBuilder();
                if (StringUtils.hasText(summary)) {
                    extra.append(summary).append("\n\n");
                } else {
                    extra.append("### 生成发货单需处理\n\n");
                }
                extra.append("**群文件发送失败：**");
                if (!shipSend.success()) {
                    extra.append(" 发货单=").append(shipSend.message()).append("；");
                }
                if (boutiqueSend != null && !boutiqueSend.success()) {
                    extra.append(" 精品ERP=").append(boutiqueSend.message()).append("；");
                }
                if (coldSend != null && !coldSend.success()) {
                    extra.append(" 冷鲜ERP=").append(coldSend.message()).append("；");
                }
                extra.append(" 请检查机器人群发文件权限。");
                summary = extra.toString().trim();
            }
            // 文件发送成功且无业务问题时：summary 保持空，不回结果消息体
        } else {
            log.info("order files generated ship={} boutique={} cold={} bytes={},{},{}",
                    ship, boutique, cold,
                    generated.shipSheet().length,
                    generated.boutiqueErp() == null ? 0 : generated.boutiqueErp().length,
                    generated.coldErp() == null ? 0 : generated.coldErp().length);
            String deliverProblem = "**文件未投递群：** 当前非群聊或未配置钉钉群发。";
            summary = StringUtils.hasText(summary) ? summary + "\n\n" + deliverProblem : deliverProblem;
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

    private static boolean isTriggerOnly(String t) {
        String s = t.replaceAll("\\s+", "");
        return s.equals("生成发货单") || s.equals("发货单") || s.equals("导单")
                || s.equals("导入订单") || s.equals("生成导入表")
                || s.equals("重新生成") || s.equals("订单导入") || s.equals("导单帮我");
    }
}
