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

@Slf4j
@Component
@RequiredArgsConstructor
public class OrderImportRobotHandler {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final OrderImportService orderImportService;
    private final RobotSessionService sessionService;
    private final ObjectProvider<DingTalkCalendarClient> dingTalkCalendarClient;

    public RobotReply handle(RobotSessionService.Session session, String text, String utteranceType,
                             String conversationType, String conversationId, String staffId,
                             String sessionWebhook) {
        String t = text == null ? "" : text.trim();
        if ("cancel".equals(utteranceType) || "取消".equals(t) || "算了".equals(t)) {
            sessionService.clear(session.sessionKey());
            return RobotReply.text("已退出导单。");
        }
        if ("prompt".equals(utteranceType) || isTriggerOnly(t)) {
            sessionService.save(session.sessionKey(), RobotProductRules.STATE_WAIT_ORDER,
                    RobotProductRules.INTENT_ORDER_IMPORT, java.util.Map.of());
            return RobotReply.text("请发送标准订单文本（含发件人/收件人/地址/产品），"
                    + "或发送已确认的发货单 Excel。\n"
                    + "地址不完整时会标 BLOCK，不会进入 ERP 导入表。");
        }

        try {
            OrderImportService.GeneratedFiles generated;
            if (orderImportService.looksLikeOrderText(t) || "provide_text".equals(utteranceType)
                    || RobotProductRules.STATE_WAIT_ORDER.equals(session.state())) {
                if (!orderImportService.looksLikeOrderText(t) && isTriggerOnly(t)) {
                    return RobotReply.text("未识别到订单正文，请粘贴完整标准格式后重试。");
                }
                if (!orderImportService.looksLikeOrderText(t)) {
                    sessionService.save(session.sessionKey(), RobotProductRules.STATE_WAIT_ORDER,
                            RobotProductRules.INTENT_ORDER_IMPORT, java.util.Map.of());
                    return RobotReply.text("请发送完整订单文本（需含收件人、地址、产品）。");
                }
                generated = orderImportService.generateFromText(t);
            } else {
                return RobotReply.text("未识别为导单内容。可发送「导单」开始，或直接粘贴标准订单文本。");
            }

            String stamp = LocalDateTime.now().format(FILE_TS);
            Path dir = Files.createTempDirectory("robot-order-");
            Path ship = dir.resolve("ship-" + stamp + ".xlsx");
            Path review = dir.resolve("review-" + stamp + ".xlsx");
            Path erp = dir.resolve("erp-" + stamp + ".xlsx");
            Files.write(ship, generated.shipSheet());
            Files.write(review, generated.reviewSheet());
            Files.write(erp, generated.erpSheet());

            String summary = generated.summaryMarkdown();
            boolean group = "2".equals(conversationType);
            DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
            if (group && client != null && StringUtils.hasText(conversationId)) {
                var shipSend = client.sendRobotGroupFile(conversationId, ship, "发货单-" + stamp + ".xlsx");
                var reviewSend = client.sendRobotGroupFile(conversationId, review, "核对汇总-" + stamp + ".xlsx");
                DingTalkCalendarClient.NoticeCall erpSend = null;
                if (generated.batch().importableCount() > 0) {
                    erpSend = client.sendRobotGroupFile(conversationId, erp, "ERP导入-" + stamp + ".xlsx");
                }
                StringBuilder extra = new StringBuilder();
                boolean fileFail = !shipSend.success() || !reviewSend.success()
                        || (erpSend != null && !erpSend.success());
                if (fileFail) {
                    extra.append("\n\n**群文件发送部分失败**：");
                    if (!shipSend.success()) {
                        extra.append("发货单=").append(shipSend.message()).append("；");
                    }
                    if (!reviewSend.success()) {
                        extra.append("核对表=").append(reviewSend.message()).append("；");
                    }
                    if (erpSend != null && !erpSend.success()) {
                        extra.append("ERP表=").append(erpSend.message()).append("；");
                    }
                    extra.append("请检查机器人群发文件权限（sampleFile）。");
                } else {
                    extra.append("\n\n文件已发到本群，请查收附件。");
                }
                summary = summary + extra;
            } else {
                summary = summary + "\n\n（当前非群聊或未配置钉钉群发：已生成文件但未投递群附件。"
                        + "请在下单群 @我 使用导单。）";
                log.info("order files generated ship={} review={} erp={} bytes={},{},{}",
                        ship, review, erp,
                        generated.shipSheet().length, generated.reviewSheet().length, generated.erpSheet().length);
            }

            sessionService.clear(session.sessionKey());
            // 清理临时目录（发送后）
            try {
                Files.deleteIfExists(ship);
                Files.deleteIfExists(review);
                Files.deleteIfExists(erp);
                Files.deleteIfExists(dir);
            } catch (Exception ignored) {
                // temp cleanup best-effort
            }
            return RobotReply.text(summary);
        } catch (Exception ex) {
            log.warn("order import failed: {}", ex.getMessage(), ex);
            return RobotReply.text("导单处理失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    public RobotReply handleShipSheetBytes(RobotSessionService.Session session, byte[] bytes,
                                           String conversationType, String conversationId) {
        try {
            OrderImportService.GeneratedFiles generated = orderImportService.generateFromShipSheet(bytes);
            String stamp = LocalDateTime.now().format(FILE_TS);
            Path dir = Files.createTempDirectory("robot-order-");
            Path ship = dir.resolve("ship-" + stamp + ".xlsx");
            Path review = dir.resolve("review-" + stamp + ".xlsx");
            Path erp = dir.resolve("erp-" + stamp + ".xlsx");
            Files.write(ship, generated.shipSheet());
            Files.write(review, generated.reviewSheet());
            Files.write(erp, generated.erpSheet());
            String summary = generated.summaryMarkdown();
            DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
            if ("2".equals(conversationType) && client != null && StringUtils.hasText(conversationId)) {
                client.sendRobotGroupFile(conversationId, ship, "发货单-" + stamp + ".xlsx");
                client.sendRobotGroupFile(conversationId, review, "核对汇总-" + stamp + ".xlsx");
                if (generated.batch().importableCount() > 0) {
                    client.sendRobotGroupFile(conversationId, erp, "ERP导入-" + stamp + ".xlsx");
                }
                summary = summary + "\n\n文件已发到本群，请查收附件。";
            }
            sessionService.clear(session.sessionKey());
            Files.deleteIfExists(ship);
            Files.deleteIfExists(review);
            Files.deleteIfExists(erp);
            Files.deleteIfExists(dir);
            return RobotReply.text(summary);
        } catch (Exception ex) {
            log.warn("order ship sheet import failed: {}", ex.getMessage(), ex);
            return RobotReply.text("发货单解析失败：" + (ex.getMessage() == null ? "请检查模板" : ex.getMessage()));
        }
    }

    private static boolean isTriggerOnly(String t) {
        String s = t.replaceAll("\\s+", "");
        return s.equals("导单") || s.equals("导入订单") || s.equals("生成导入表")
                || s.equals("重新生成") || s.equals("订单导入") || s.equals("导单帮我");
    }
}
