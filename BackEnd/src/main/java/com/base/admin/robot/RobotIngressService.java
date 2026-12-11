package com.base.admin.robot;

import com.base.admin.robot.order.OrderErpImportRobotHandler;
import com.base.admin.robot.order.OrderFileIngestService;
import com.base.admin.robot.order.OrderGroupMessageStore;
import com.base.admin.robot.order.OrderImportRobotHandler;
import com.base.admin.robot.order.OrderImportService;
import com.base.admin.robot.order.OrderInboxService;
import com.base.admin.robot.order.OrderShipRobotService;
import com.base.admin.robot.order.OrderWindowMerger;
import com.base.admin.service.DingTalkRobotAssistantService;
import com.dingtalk.open.app.api.models.bot.ChatbotMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 机器人统一入站：单聊直达；群首次需 @，多轮进行中可免 @；带近期对话记忆。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RobotIngressService {

    private final RobotSessionService sessionService;
    private final RobotIntentRouter intentRouter;
    private final RobotMessageLogService messageLogService;
    private final LinkMonitorRobotHandler linkMonitorRobotHandler;
    private final OrderImportRobotHandler orderImportRobotHandler;
    private final OrderErpImportRobotHandler orderErpImportRobotHandler;
    private final OrderImportService orderImportService;
    private final OrderInboxService orderInboxService;
    private final OrderGroupMessageStore orderGroupMessageStore;
    private final OrderFileIngestService orderFileIngestService;
    private final OrderShipRobotService orderShipRobotService;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<DingTalkRobotAssistantService> dingTalkRobotAssistantService;

    private final ExecutorService worker = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "robot-ingress");
        t.setDaemon(true);
        return t;
    });

    public void handle(ChatbotMessage message) {
        handle(message, "");
    }

    public void handle(ChatbotMessage message, String streamRobotCode) {
        if (message == null) {
            return;
        }
        String incomingRobot = blank(readString(message, "getRobotCode", "robotCode"));
        if (!StringUtils.hasText(incomingRobot)) {
            incomingRobot = blank(streamRobotCode);
        }
        RobotCallContext.set(incomingRobot);
        try {
            handleMessage(message, incomingRobot);
        } finally {
            RobotCallContext.clear();
        }
    }

    private void handleMessage(ChatbotMessage message, String streamRobotCode) {
        String conversationType = blank(message.getConversationType());
        if (!"1".equals(conversationType) && !"2".equals(conversationType)) {
            conversationType = "1";
        }
        String conversationId = blank(readString(message, "getConversationId", "getOpenConversationId"));
        String staffId = blank(message.getSenderStaffId());
        String webhook = message.getSessionWebhook();
        String text = extractText(message);
        text = stripAtMentions(text);
        FileRef fileRef = extractFile(message);
        String fileError = "";
        int fileBlocks = 0;
        String robotCode = blank(streamRobotCode);
        boolean shipRobot = orderShipRobotService.isShipRobot(robotCode);
        boolean shipOwnsGroupImport = shipRobot && orderShipRobotService.sameAsMainRobot();
        boolean recordOrders = (shipRobot && !"2".equals(conversationType))
                || ("2".equals(conversationType) && (!shipRobot || shipOwnsGroupImport));
        if (recordOrders && fileRef != null && StringUtils.hasText(conversationId)) {
            OrderFileIngestService.IngestResult ingested = orderFileIngestService.ingest(
                    conversationId, message.getMsgId(), staffId, blank(message.getSenderNick()),
                    fileRef.downloadCode(), fileRef.fileName(), robotCode, message.getCreateAt());
            fileBlocks = ingested.blocks();
            fileError = ingested.error() == null ? "" : ingested.error();
            log.info("robot file message cid={} name={} blocks={} err={}",
                    conversationId, fileRef.fileName(), fileBlocks, fileError);
        }
        java.util.List<FileRef> pictures = extractPictures(message);
        for (int i = 0; recordOrders && i < pictures.size(); i++) {
            if (!StringUtils.hasText(conversationId)) {
                break;
            }
            FileRef pic = pictures.get(i);
            String picMsgId = (message.getMsgId() == null ? "pic" : message.getMsgId()) + "-img" + i;
            OrderFileIngestService.IngestResult ingested = orderFileIngestService.ingest(
                    conversationId, picMsgId, staffId, blank(message.getSenderNick()),
                    pic.downloadCode(), pic.fileName(), robotCode, message.getCreateAt());
            fileBlocks += ingested.blocks();
            if (StringUtils.hasText(ingested.error())) {
                fileError = ingested.error();
            }
            if (fileRef == null) {
                fileRef = pic;
            }
            log.info("robot picture message cid={} blocks={} err={}",
                    conversationId, ingested.blocks(), ingested.error());
        }

        boolean mentioned = isMentioned(message, text);
        if (recordOrders && StringUtils.hasText(text) && StringUtils.hasText(conversationId)
                && ("2".equals(conversationType) || "1".equals(conversationType))) {
            String nick = blank(message.getSenderNick());
            String senderType = (nick.contains("小灵通") || nick.contains("机器人")) ? "bot" : "user";
            orderGroupMessageStore.remember(conversationId, message.getMsgId(), staffId, nick,
                    senderType, text, message.getCreateAt());
        }
        if ("2".equals(conversationType)) {
            boolean multiTurn = RobotProductRules.GROUP_MULTI_TURN_SKIP_AT
                    && sessionService.hasActiveMultiTurn(conversationType, conversationId, staffId);
            if (!mentioned && !multiTurn) {
                // 群消息回调若投递了未 @ 的消息，先收录订单文本，供「生成发货单」汇总
                if (recordOrders && StringUtils.hasText(text) && StringUtils.hasText(conversationId)) {
                    orderInboxService.collect(conversationId, staffId, text);
                    messageLogService.logIn(staffId, conversationId, conversationType, "", text);
                }
                log.info("robot store group message without @ conversationId={}", conversationId);
                return;
            }
            if (!mentioned && multiTurn) {
                log.info("robot accept group message without @ due to active multi-turn staffId={}", staffId);
            }
            String groupTitle = blank(readString(message, "getConversationTitle", "getTitle"));
            Long webhookExpireMs = null;
            Object exp = readObject(message, "getSessionWebhookExpiredTime", "sessionWebhookExpiredTime");
            if (exp instanceof Number n) {
                webhookExpireMs = n.longValue();
            } else if (exp != null) {
                try {
                    webhookExpireMs = Long.parseLong(String.valueOf(exp).trim());
                } catch (Exception ignored) {
                    // keep null
                }
            }
            upsertGroupProfile(conversationId, groupTitle, webhook, webhookExpireMs);
        }

        DingTalkRobotAssistantService assistant = dingTalkRobotAssistantService.getObject();
        if (!StringUtils.hasText(text)) {
            if (fileRef != null) {
                if (fileBlocks > 0) {
                    assistant.replyPlain(webhook, fileRecordedReply(conversationType, shipRobot, shipOwnsGroupImport));
                } else if (shipRobot && "2".equals(conversationType) && !shipOwnsGroupImport) {
                    assistant.replyPlain(webhook, "发货单请在与我的单聊中发送「生成发货单」。");
                } else if (!shipRobot && "1".equals(conversationType)) {
                    assistant.replyPlain(webhook, "生成发货单请在发货单机器人单聊中发送订单，并发送「生成发货单」。");
                } else {
                    assistant.replyPlain(webhook, StringUtils.hasText(fileError) ? fileError : "文件或截图未解析出订单内容。");
                }
                return;
            }
            if ("2".equals(conversationType)) {
                assistant.replyPlain(webhook, groupCapabilityHint());
            } else if (shipRobot) {
                assistant.replyPlain(webhook, "请发文字。单聊可说：生成发货单 / 帮助");
            } else {
                assistant.replyPlain(webhook,
                        "请发文字。可说：查某人闲忙 / 帮我监控一个链接 / 帮助");
            }
            return;
        }

        messageLogService.logIn(staffId, conversationId, conversationType, "", text);
        String finalType = conversationType;
        String finalText = text.trim();
        String finalWebhook = webhook;
        String finalRobot = robotCode;
        worker.execute(() -> {
            RobotCallContext.set(finalRobot);
            DingTalkRobotAssistantService asst = dingTalkRobotAssistantService.getObject();
            try {
                RobotReply reply = process(finalType, conversationId, staffId, finalText, finalWebhook, finalRobot);
                asst.replyRobot(webhook, reply);
                messageLogService.logOut(staffId, conversationId, finalType, "",
                        reply.markdown(), true, "");
            } catch (Exception ex) {
                log.warn("robot ingress failed: {}", ex.getMessage(), ex);
                asst.replyPlain(webhook,
                        "处理失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
                messageLogService.logOut(staffId, conversationId, finalType, "", "", false, ex.getMessage());
            } finally {
                RobotCallContext.clear();
            }
        });
    }

    private static String fileRecordedReply(String conversationType, boolean shipRobot, boolean shipOwnsGroupImport) {
        if ("2".equals(conversationType) && (!shipRobot || shipOwnsGroupImport)) {
            return "已记下文件或截图中的订单。";
        }
        if (shipRobot) {
            return "已记下文件或截图中的订单。生成发货单请发送「生成发货单」。";
        }
        return "已记下文件或截图中的订单。生成发货单请在发货单机器人单聊中发送「生成发货单」。";
    }

    private RobotReply process(String conversationType, String conversationId, String staffId, String text,
                               String sessionWebhook, String robotCode) {
        boolean shipRobot = orderShipRobotService.isShipRobot(robotCode);
        boolean group = "2".equals(conversationType);
        boolean shipOwnsGroupImport = shipRobot && orderShipRobotService.sameAsMainRobot();
        boolean shipPrivate = shipRobot && !group;
        boolean groupImportRobot = group && (!shipRobot || shipOwnsGroupImport);
        DingTalkRobotAssistantService assistant = dingTalkRobotAssistantService.getObject();
        RobotReply del = linkMonitorRobotHandler.handleDeleteCommand(text, staffId);
        if (del != null) {
            return del;
        }
        if (assistant.isLegacyCommand(text)) {
            return assistant.handleLegacyCommandAsReply(staffId, text);
        }

        RobotSessionService.Session session = sessionService.getOrCreate(conversationType, conversationId, staffId);
        RobotIntentRouter.RouteResult route = intentRouter.route(session, text);
        String intent = route.intentCode();
        Long userId = findUserIdByStaff(staffId);

        if (shipRobot && group && !shipOwnsGroupImport) {
            return RobotReply.text("发货单请在与我的单聊中发送「生成发货单」。");
        }
        if (!shipRobot && !group && isShipPrivateRequest(text, intent)) {
            return RobotReply.text("生成发货单请在发货单机器人单聊中发送订单，并发送「生成发货单」。");
        }

        if ((shipPrivate || groupImportRobot)
                && intentRouter.isIntentEnabled(RobotProductRules.INTENT_ORDER_IMPORT)
                && StringUtils.hasText(conversationId)) {
            String corrected = orderInboxService.tryCorrect(conversationId, staffId, text);
            if (corrected != null) {
                sessionService.appendTurn(session.sessionKey(), "user", text, RobotProductRules.INTENT_ORDER_IMPORT);
                RobotReply reply = RobotReply.text(corrected);
                sessionService.appendTurn(session.sessionKey(), "assistant",
                        reply.markdown() == null ? "" : reply.markdown(), RobotProductRules.INTENT_ORDER_IMPORT);
                return reply;
            }
        }

        // 订单正文：收录待汇总，不走闲忙/帮助误触出表
        if (!RobotProductRules.INTENT_ORDER_IMPORT.equals(intent)
                && (orderImportService.looksLikeOrderText(text) || OrderWindowMerger.isCorrectionMessage(text)
                || OrderWindowMerger.looksLikeCorrection(text))
                && intentRouter.isIntentEnabled(RobotProductRules.INTENT_ORDER_IMPORT)
                && StringUtils.hasText(conversationId)
                && (shipPrivate || groupImportRobot)) {
            boolean correction = OrderWindowMerger.isCorrectionMessage(text);
            String correctionText = correction ? orderInboxService.correctionReply(conversationId, text) : "";
            orderInboxService.collect(conversationId, staffId, text);
            intent = RobotProductRules.INTENT_ORDER_IMPORT;
            sessionService.appendTurn(session.sessionKey(), "user", text, intent);
            RobotReply collected = RobotReply.text(correction
                    ? correctionText
                    : ("2".equals(conversationType)
                    ? "已记下本条订单。"
                    : "已记下本条。生成发货单请发送「生成发货单」。"));
            sessionService.appendTurn(session.sessionKey(), "assistant",
                    collected.markdown() == null ? "" : collected.markdown(), intent);
            return collected;
        }

        sessionService.appendTurn(session.sessionKey(), "user", text, intent);
        // appendTurn 后重新读会话（含历史）
        session = sessionService.get(session.sessionKey());

        RobotReply reply;
        if (RobotProductRules.INTENT_HELP.equals(intent)) {
            if ("cancel".equals(route.utteranceType())) {
                sessionService.clear(session.sessionKey());
                reply = RobotReply.text("已退出当前多轮对话。");
            } else if ("2".equals(conversationType)) {
                reply = RobotReply.text(groupCapabilityHint());
            } else if (shipPrivate) {
                reply = RobotReply.text("我是发货单机器人。请发送已确认的订单文字或发货单文件，然后发送「生成发货单」。");
            } else {
                reply = helpReply();
            }
        } else if (RobotProductRules.INTENT_ORDER_IMPORT.equals(intent)) {
            if (shipPrivate || groupImportRobot) {
                reply = orderImportRobotHandler.handle(session, text, route.utteranceType(),
                        conversationType, conversationId, staffId, sessionWebhook);
            } else if (shipRobot) {
                reply = RobotReply.text("发货单请在与我的单聊中发送「生成发货单」。");
            } else {
                reply = RobotReply.text(group
                        ? "请把已确认的订单文字或发货单文件发到群里并 @我。生成导入文件请 @我 发送「生成导入文件」。"
                        : "生成发货单请在发货单机器人单聊中发送「生成发货单」。");
            }
        } else if (RobotProductRules.INTENT_ORDER_ERP.equals(intent)) {
            reply = orderErpImportRobotHandler.handle(session, text, route.utteranceType(),
                    conversationType, conversationId);
        } else if (RobotProductRules.INTENT_LINK_ADD.equals(intent)) {
            reply = linkMonitorRobotHandler.handleAdd(session, text, route.utteranceType(), staffId, userId);
        } else if (RobotProductRules.INTENT_LINK_LIST.equals(intent)) {
            reply = linkMonitorRobotHandler.handleList();
        } else if (RobotProductRules.INTENT_LINK_ABNORMAL.equals(intent)) {
            reply = linkMonitorRobotHandler.handleAbnormal();
        } else if (RobotProductRules.INTENT_LINK_DELETE.equals(intent)) {
            reply = linkMonitorRobotHandler.handleDelete(staffId);
        } else if (RobotProductRules.INTENT_CALENDAR_FREEBUSY.equals(intent)) {
            if ("2".equals(conversationType) && !RobotProductRules.CALENDAR_ALLOWED_IN_GROUP) {
                reply = RobotReply.text("群聊暂未开放闲忙查询。");
            } else {
                reply = assistant.processAskAsRobotReply(staffId, text);
            }
        } else {
            reply = helpReply();
        }
        sessionService.appendTurn(session.sessionKey(), "assistant",
                reply.markdown() == null ? "" : reply.markdown(), intent);
        return reply;
    }

    private boolean isShipPrivateRequest(String text, String intent) {
        if (RobotProductRules.INTENT_ORDER_IMPORT.equals(intent)) {
            return true;
        }
        return orderImportService.looksLikeOrderText(text)
                || OrderWindowMerger.isCorrectionMessage(text)
                || OrderWindowMerger.looksLikeCorrection(text);
    }

    private RobotReply helpReply() {
        List<String> lines = jdbc.query("""
                SELECT intent_name, sample_utterances FROM robot_intent
                WHERE enabled = 1 AND is_active = 1 ORDER BY sort_order ASC, id ASC
                """, (rs, i) -> "- " + rs.getString(1) + "：例如「"
                + firstSample(rs.getString(2)) + "」");
        StringBuilder sb = new StringBuilder("我是企业机器人，目前支持：\n");
        for (String line : lines) {
            sb.append(line).append("\n");
        }
        sb.append("\n下单群：发送已确认的订单文字或发货单文件并 @我；@我 发「生成导入文件」生成 ERP 导入表。发货单请在单聊发送「生成发货单」。")
                .append("\n其它能力请 @ 我发起；添加链接监控后请点卡片填写。")
                .append("群内添加的监控，告警会推回该群。每天 09:30 探测。");
        return RobotReply.text(sb.toString());
    }

    /** 群里只 @、未说内容时的能力提示。 */
    private static String groupCapabilityHint() {
        return """
                本群可对我说：

                1）记录订单
                   群里发来的已确认订单文字或发货单文件会记下来。请 @我，未 @ 的消息机器人收不到。

                2）生成导入文件
                   汇总「上次生成成功 → 现在」（从未成功则从我进群起）的订单，发出 ERP-精品门店订单导入表格.xls（有冷鲜再加 ERP-冷鲜顺丰导入表格.xls）。
                   示例：@我 生成导入文件

                群里不生成发货单，也不导入 ERP。发货单请在单聊里发送「生成发货单」。""";
    }

    private static String firstSample(String samples) {
        if (!StringUtils.hasText(samples)) {
            return "";
        }
        String[] parts = samples.split("[;；]");
        return parts[0].trim();
    }

    private Long findUserIdByStaff(String staffId) {
        if (!StringUtils.hasText(staffId)) {
            return null;
        }
        return jdbc.query("""
                SELECT u.user_id
                FROM hr_user_dingtalk d
                INNER JOIN sys_user u ON u.user_id = d.user_id AND u.is_active = 1
                WHERE d.is_active = 1 AND d.dingtalk_user_id = ?
                LIMIT 1
                """, rs -> rs.next() ? rs.getLong(1) : null, staffId.trim());
    }

    private void upsertGroupProfile(String conversationId, String title, String sessionWebhook, Long webhookExpireMs) {
        if (!StringUtils.hasText(conversationId)) {
            return;
        }
        String t = title == null ? "" : title.trim();
        if (t.length() > 200) {
            t = t.substring(0, 200);
        }
        String wh = sessionWebhook == null ? "" : sessionWebhook.trim();
        if (wh.length() > 1000) {
            wh = wh.substring(0, 1000);
        }
        java.sql.Timestamp expireTs = null;
        if (webhookExpireMs != null && webhookExpireMs > 0) {
            expireTs = new java.sql.Timestamp(webhookExpireMs);
        } else if (StringUtils.hasText(wh)) {
            // 未给过期时间时默认 90 分钟（贴近钉钉 sessionWebhook 常见有效期）
            expireTs = java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().plusMinutes(90));
        }
        jdbc.update("""
                INSERT INTO robot_group_profile
                  (open_conversation_id, title, enabled, session_webhook, session_webhook_expire_at,
                   joined_at, is_active)
                VALUES (?, ?, 1, ?, ?, NOW(), 1)
                ON DUPLICATE KEY UPDATE
                  title = IF(VALUES(title) <> '', VALUES(title), title),
                  session_webhook = IF(VALUES(session_webhook) <> '', VALUES(session_webhook), session_webhook),
                  session_webhook_expire_at = IF(VALUES(session_webhook) <> '', VALUES(session_webhook_expire_at), session_webhook_expire_at),
                  joined_at = COALESCE(joined_at, create_time, NOW()),
                  update_time = NOW(), is_active = 1
                """, conversationId, t, wh, expireTs);
    }

    private static boolean isMentioned(ChatbotMessage message, String text) {
        Object inAt = readObject(message, "getIsInAtList", "isInAtList");
        if (Boolean.TRUE.equals(inAt)) {
            return true;
        }
        if (Boolean.FALSE.equals(inAt)) {
            return StringUtils.hasText(text) && text.contains("@");
        }
        // 无法判断时：Stream 通常只推送 @ 机器人的群消息
        return true;
    }

    private record FileRef(String downloadCode, String fileName) {
    }

    /** 截图 / 图片消息，以及富文本里的图片。 */
    private static java.util.List<FileRef> extractPictures(ChatbotMessage message) {
        java.util.List<FileRef> out = new java.util.ArrayList<>();
        if (message == null) {
            return out;
        }
        String type = message.getMsgtype() == null ? "" : message.getMsgtype().trim();
        com.dingtalk.open.app.api.models.bot.MessageContent content = message.getContent();
        if (content == null) {
            content = message.getText();
        }
        if (content == null) {
            return out;
        }
        if ("picture".equalsIgnoreCase(type) || "image".equalsIgnoreCase(type)) {
            String code = StringUtils.hasText(content.getDownloadCode())
                    ? content.getDownloadCode() : content.getPictureDownloadCode();
            if (StringUtils.hasText(code)) {
                out.add(new FileRef(code.trim(), "screenshot.png"));
            }
        }
        if (content.getRichText() != null) {
            int i = 0;
            for (com.dingtalk.open.app.api.models.bot.MessageContent part : content.getRichText()) {
                if (part == null) {
                    continue;
                }
                String code = StringUtils.hasText(part.getDownloadCode())
                        ? part.getDownloadCode() : part.getPictureDownloadCode();
                String partType = part.getType() == null ? "" : part.getType();
                if (StringUtils.hasText(code) && (partType.toLowerCase().contains("picture")
                        || partType.toLowerCase().contains("image")
                        || !StringUtils.hasText(part.getText()))) {
                    out.add(new FileRef(code.trim(), "screenshot-" + (i++) + ".png"));
                }
            }
        }
        return out;
    }

    /** 文件消息，以及内容里带 downloadCode 的附件。 */
    private static FileRef extractFile(ChatbotMessage message) {
        if (message == null) {
            return null;
        }
        String type = message.getMsgtype() == null ? "" : message.getMsgtype().trim();
        com.dingtalk.open.app.api.models.bot.MessageContent content = message.getContent();
        if (content == null) {
            content = message.getText();
        }
        if (content == null) {
            return null;
        }
        String downloadCode = content.getDownloadCode();
        if (!StringUtils.hasText(downloadCode)) {
            return null;
        }
        boolean fileLike = "file".equalsIgnoreCase(type)
                || StringUtils.hasText(content.getFileName())
                || StringUtils.hasText(content.getFileId());
        if (!fileLike && !"file".equalsIgnoreCase(type)) {
            // 图片没有文件名，不当作订单文件
            if ("picture".equalsIgnoreCase(type) || "image".equalsIgnoreCase(type)) {
                return null;
            }
        }
        if (!fileLike && !"file".equalsIgnoreCase(type) && !StringUtils.hasText(content.getFileName())) {
            return null;
        }
        String name = content.getFileName();
        return new FileRef(downloadCode.trim(), name == null ? "" : name.trim());
    }

    private static String extractText(ChatbotMessage message) {
        try {
            Object text = message.getText();
            if (text == null) {
                return "";
            }
            Method content = text.getClass().getMethod("getContent");
            Object v = content.invoke(text);
            String main = v == null ? "" : String.valueOf(v);
            StringBuilder sb = new StringBuilder(main == null ? "" : main);
            try {
                Method rich = text.getClass().getMethod("getRichText");
                Object parts = rich.invoke(text);
                if (parts instanceof java.util.List<?> list) {
                    for (Object part : list) {
                        if (part == null) {
                            continue;
                        }
                        String piece = "";
                        try {
                            Object pv = part.getClass().getMethod("getText").invoke(part);
                            piece = pv == null ? "" : String.valueOf(pv);
                        } catch (Exception ignored) {
                            // ignore
                        }
                        if (!StringUtils.hasText(piece)) {
                            try {
                                Object pv = part.getClass().getMethod("getContent").invoke(part);
                                piece = pv == null ? "" : String.valueOf(pv);
                            } catch (Exception ignored) {
                                // ignore
                            }
                        }
                        if (StringUtils.hasText(piece) && !sb.toString().contains(piece)) {
                            if (!sb.isEmpty()) {
                                sb.append('\n');
                            }
                            sb.append(piece.trim());
                        }
                    }
                }
            } catch (Exception ignored) {
                // 无富文本时只使用正文
            }
            return sb.toString();
        } catch (Exception ex) {
            return "";
        }
    }

    /**
     * 去掉 @某人，但必须保留换行：导单等多行正文依赖按行解析，
     * 若把 \\s+ 压成单空格会把整单揉成一行导致 0 行出表。
     */
    public static String stripAtMentions(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        String cleaned = text.replaceAll("@[\\w\\u4e00-\\u9fa5\\-]+", " ");
        String[] lines = cleaned.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(lines[i].replaceAll("[ \\t\\u00A0]+", " ").trim());
        }
        // 去掉首尾空行，中间空行保留（收件人块分隔）
        return sb.toString().replaceAll("^\n+", "").replaceAll("\n+$", "");
    }

    private static String readString(Object target, String... getters) {
        Object v = readObject(target, getters);
        return v == null ? "" : String.valueOf(v);
    }

    private static Object readObject(Object target, String... getters) {
        if (target == null || getters == null) {
            return null;
        }
        for (String g : getters) {
            try {
                Method m = target.getClass().getMethod(g);
                return m.invoke(target);
            } catch (Exception ignored) {
                // try next
            }
        }
        return null;
    }

    private static String blank(String s) {
        return s == null ? "" : s.trim();
    }
}
