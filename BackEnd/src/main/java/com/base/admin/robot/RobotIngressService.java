package com.base.admin.robot;

import com.base.admin.robot.order.OrderAddonIntent;
import com.base.admin.robot.order.OrderCollectedRecallService;
import com.base.admin.robot.order.OrderDwsAuthWatch;
import com.base.admin.robot.order.OrderCollectGate;
import com.base.admin.robot.order.OrderErpAssistRobotHandler;
import com.base.admin.robot.order.OrderErpImportRobotHandler;
import com.base.admin.robot.order.OrderErpRobotService;
import com.base.admin.robot.order.OrderFileContentParser;
import com.base.admin.robot.order.OrderFileIngestService;
import com.base.admin.robot.order.OrderGroupMentionCollector;
import com.base.admin.robot.order.OrderGroupMessageStore;
import com.base.admin.robot.order.OrderImportRobotHandler;
import com.base.admin.robot.order.OrderImportService;
import com.base.admin.robot.order.OrderInboxService;
import com.base.admin.robot.order.OrderLogisticsUtteranceParser;
import com.base.admin.robot.order.OrderRobotAgentService;
import com.base.admin.robot.order.OrderShipRobotService;
import com.base.admin.robot.order.OrderStructuredStoreService;
import com.base.admin.robot.order.OrderUnmentionedCatchService;
import com.base.admin.robot.order.OrderWindowMerger;
import com.base.admin.robot.order.RobotAgentCode;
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
import java.util.concurrent.ConcurrentHashMap;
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
    private final OrderErpAssistRobotHandler orderErpAssistRobotHandler;
    private final OrderImportService orderImportService;
    private final OrderInboxService orderInboxService;
    private final OrderGroupMessageStore orderGroupMessageStore;
    private final OrderFileIngestService orderFileIngestService;
    private final OrderShipRobotService orderShipRobotService;
    private final OrderRobotAgentService orderRobotAgentService;
    private final OrderStructuredStoreService orderStructuredStoreService;
    private final OrderGroupMentionCollector orderGroupMentionCollector;
    private final OrderUnmentionedCatchService orderUnmentionedCatchService;
    private final OrderCollectGate orderCollectGate;
    private final OrderCollectedRecallService orderCollectedRecallService;
    private final OrderDwsAuthWatch orderDwsAuthWatch;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<DingTalkRobotAssistantService> dingTalkRobotAssistantService;

    private final ExecutorService worker = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "robot-ingress");
        t.setDaemon(true);
        return t;
    });
    private final ConcurrentHashMap<String, Long> seenMessageIds = new ConcurrentHashMap<>();

    private boolean duplicateMessage(String msgId) {
        if (!StringUtils.hasText(msgId)) {
            return false;
        }
        long now = System.currentTimeMillis();
        Long first = seenMessageIds.putIfAbsent(msgId.trim(), now);
        if (seenMessageIds.size() > 500) {
            seenMessageIds.entrySet().removeIf(e -> now - e.getValue() > 10 * 60_000L);
        }
        if (first == null) {
            return false;
        }
        if (now - first < 10 * 60_000L) {
            return true;
        }
        seenMessageIds.put(msgId.trim(), now);
        return false;
    }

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
        String text = extractText(message);
        String staffId = blank(message.getSenderStaffId());
        if (OrderCollectedRecallService.looksLikeRecall(message.getMsgtype(), recallType(message), text)) {
            String recalled = OrderCollectedRecallService.recalledMessageId(message.getMsgId(), text);
            int n = orderCollectedRecallService.withdraw(conversationId, recalled);
            if (n == 0 && text != null && text.contains("撤回了一条消息")) {
                n = orderCollectedRecallService.withdrawLatest(conversationId, staffId);
            }
            log.info("order message recalled cid={} msgId={} rows={}", conversationId, recalled, n);
            return;
        }
        if (duplicateMessage(message.getMsgId())) {
            log.info("robot skip duplicate message msgId={}", message.getMsgId());
            return;
        }
        String webhook = message.getSessionWebhook();
        text = stripAtMentions(text);
        if ("1".equals(conversationType)
                && orderDwsAuthWatch.asksStatus(text)
                && orderDwsAuthWatch.isWangFangyang(staffId, blank(message.getSenderNick()))) {
            DingTalkRobotAssistantService assistant = dingTalkRobotAssistantService.getObject();
            String reply = orderDwsAuthWatch.statusReply();
            assistant.replyPlain(webhook, reply);
            messageLogService.logIn(staffId, conversationId, conversationType, "", text, message.getMsgId());
            messageLogService.logOut(staffId, conversationId, conversationType, "", reply, true, "");
            return;
        }
        FileRef fileRef = extractFile(message);
        String fileError = "";
        int fileBlocks = 0;
        byte[] shipSpreadsheet = null;
        java.util.List<String> parsedFileTexts = new java.util.ArrayList<>();
        java.util.List<String> shipRawPieces = new java.util.ArrayList<>();
        java.util.List<String> pictureTexts = new java.util.ArrayList<>();
        java.util.List<String> pictureRaws = new java.util.ArrayList<>();
        String robotCode = blank(streamRobotCode);
        RobotAgentCode agent = orderRobotAgentService.resolve(robotCode);
        boolean shipRobot = agent == RobotAgentCode.SHIP;
        boolean erpRobot = agent == RobotAgentCode.ERP;
        boolean shipOwnsGroupImport = shipRobot && orderShipRobotService.sameAsMainRobot();
        String groupTitleEarly = "2".equals(conversationType)
                ? blank(readString(message, "getConversationTitle", "getTitle")) : "";
        boolean orderGroup = agent == RobotAgentCode.COLLECT
                && "2".equals(conversationType)
                && isOrderGroup(conversationId, groupTitleEarly);
        // C7：群内文字必须 @。发货单文件在钉钉里无法和 @ 放在同一条消息，下单群的文件/图片免 @ 收集。
        boolean recordOrders = (shipRobot && !"2".equals(conversationType))
                || (agent == RobotAgentCode.COLLECT && "2".equals(conversationType));
        boolean mentionedEarly = "2".equals(conversationType) && isMentioned(message, text);
        boolean orderGroupFile = orderGroup && "2".equals(conversationType);
        boolean shipPrivateEarly = shipRobot && "1".equals(conversationType);
        // 下单群文件无法和 @ 放在同一条。先解析暂存，等这个人只 @、没发正文时再入库。
        boolean holdForAt = orderGroup && !mentionedEarly;
        boolean holdCollect = orderGroup && StringUtils.hasText(conversationId)
                && !StringUtils.hasText(OrderErpAssistRobotHandler.groupWakeAction(text));
        if (holdCollect) {
            orderCollectGate.begin(conversationId);
        }
        try {
        if (recordOrders && fileRef != null && StringUtils.hasText(conversationId)
                && (!"2".equals(conversationType) || mentionedEarly || orderGroupFile)) {
            OrderFileIngestService.IngestResult ingested = orderFileIngestService.ingest(
                    conversationId, message.getMsgId(), staffId, blank(message.getSenderNick()),
                    fileRef.downloadCode(), fileRef.fileName(), robotCode, message.getCreateAt(),
                    !shipPrivateEarly && !holdForAt);
            fileBlocks = ingested.blocks();
            fileError = ingested.error() == null ? "" : ingested.error();
            if (ingested.texts() != null) {
                parsedFileTexts.addAll(ingested.texts());
            }
            if (shipPrivateEarly && ingested.spreadsheet() != null && ingested.spreadsheet().length > 0) {
                shipSpreadsheet = ingested.spreadsheet();
            }
            if (shipPrivateEarly) {
                rememberShipRaw(shipRawPieces, ingested);
            }
            log.info("robot file message cid={} name={} blocks={} err={}",
                    conversationId, fileRef.fileName(), fileBlocks, fileError);
        }
        java.util.List<FileRef> pictures = extractPictures(message);
        for (int i = 0; recordOrders && i < pictures.size(); i++) {
            if (!StringUtils.hasText(conversationId)) {
                break;
            }
            if ("2".equals(conversationType) && !mentionedEarly && !orderGroupFile) {
                break;
            }
            FileRef pic = pictures.get(i);
            String picMsgId = (message.getMsgId() == null ? "pic" : message.getMsgId()) + "-img" + i;
            // 下单群图片改走和文字 @ 相同的收录，这里只识别，不先落一份未整理的原文。
            boolean storePicture = !shipPrivateEarly && !holdForAt && !orderGroup;
            OrderFileIngestService.IngestResult ingested = ingestDownload(
                    conversationId, picMsgId, staffId, blank(message.getSenderNick()),
                    pic, robotCode, message.getCreateAt(), storePicture);
            fileBlocks += ingested.blocks();
            if (ingested.texts() != null) {
                parsedFileTexts.addAll(ingested.texts());
                pictureTexts.addAll(ingested.texts());
            }
            if (StringUtils.hasText(ingested.error())) {
                fileError = ingested.error();
            }
            if (fileRef == null) {
                fileRef = pic;
            }
            if (shipPrivateEarly) {
                rememberShipRaw(shipRawPieces, ingested);
            }
            if (orderGroup) {
                rememberShipRaw(pictureRaws, ingested);
            }
            log.info("robot picture message cid={} blocks={} err={}",
                    conversationId, ingested.blocks(), ingested.error());
        }

        boolean erpPrivate = erpRobot && "1".equals(conversationType);
        if (erpPrivate && StringUtils.hasText(conversationId)
                && (fileRef != null || !pictures.isEmpty())) {
            java.util.List<String> sheetTexts = new java.util.ArrayList<>();
            String sheetError = "";
            String sheetName = fileRef == null ? "" : blank(fileRef.fileName());
            if (fileRef != null && StringUtils.hasText(fileRef.downloadCode())) {
                OrderFileIngestService.IngestResult ingested = orderFileIngestService.ingest(
                        conversationId, message.getMsgId(), staffId, blank(message.getSenderNick()),
                        fileRef.downloadCode(), fileRef.fileName(), robotCode, message.getCreateAt(), false);
                if (ingested.texts() != null) {
                    sheetTexts.addAll(ingested.texts());
                }
                sheetError = ingested.error() == null ? "" : ingested.error();
            }
            for (int i = 0; i < pictures.size(); i++) {
                FileRef pic = pictures.get(i);
                if (pic == null || !StringUtils.hasText(pic.downloadCode())) {
                    continue;
                }
                String picMsgId = (message.getMsgId() == null ? "pic" : message.getMsgId()) + "-img" + i;
                OrderFileIngestService.IngestResult ingested = orderFileIngestService.ingest(
                        conversationId, picMsgId, staffId, blank(message.getSenderNick()),
                        pic.downloadCode(), pic.fileName(), robotCode, message.getCreateAt(), false);
                if (ingested.texts() != null) {
                    sheetTexts.addAll(ingested.texts());
                }
                if (!StringUtils.hasText(sheetName)) {
                    sheetName = blank(pic.fileName());
                }
                if (StringUtils.hasText(ingested.error())) {
                    sheetError = ingested.error();
                }
            }
            RobotSessionService.Session sheetSession = sessionService.getOrCreate(
                    conversationType, conversationId, staffId);
            String filed = orderErpAssistRobotHandler.acceptPrivateSheet(
                    sheetSession, staffId, blank(message.getSenderNick()), sheetName,
                    message.getMsgId(), sheetTexts, sheetError);
            DingTalkRobotAssistantService assistant = dingTalkRobotAssistantService.getObject();
            assistant.replyPlain(webhook, filed);
            messageLogService.logOut(staffId, conversationId, conversationType, "", filed, true, "");
            return;
        }

        boolean mentioned = isMentioned(message, text);
        if (recordOrders && StringUtils.hasText(text) && StringUtils.hasText(conversationId)
                && ("2".equals(conversationType) || "1".equals(conversationType))
                && (!"2".equals(conversationType) || mentioned)) {
            String nick = blank(message.getSenderNick());
            String senderType = (nick.contains("小灵通") || nick.contains("机器人")) ? "bot" : "user";
            orderGroupMessageStore.remember(conversationId, message.getMsgId(), staffId, nick,
                    senderType, text, message.getCreateAt());
        }
        if ("2".equals(conversationType)) {
            // 闲忙/链接多轮可免 @；文字导单必须 @。下单群文件已在上面免 @ 入库。
            boolean multiTurn = RobotProductRules.GROUP_MULTI_TURN_SKIP_AT
                    && sessionService.hasActiveMultiTurn(conversationType, conversationId, staffId);
            if (!mentioned && !multiTurn) {
                if (orderGroup && !pictures.isEmpty()) {
                    String pictureBody = recognizedOrderBody(pictureTexts, pictureRaws);
                    if (StringUtils.hasText(pictureBody)) {
                        String msgId = blank(message.getMsgId());
                        if (!StringUtils.hasText(msgId)) {
                            msgId = "unmentioned-" + System.currentTimeMillis();
                        }
                        orderUnmentionedCatchService.hold(conversationId, msgId, staffId,
                                blank(message.getSenderNick()), message.getCreateAt(), "TEXT",
                                pictures.get(0).fileName(), pictureBody);
                    } else if (fileRef != null || StringUtils.hasText(text)) {
                        holdUnmentioned(conversationId, message, staffId, text, fileRef, parsedFileTexts);
                    }
                } else if (orderGroup && (fileRef != null || StringUtils.hasText(text))) {
                    holdUnmentioned(conversationId, message, staffId, text, fileRef, parsedFileTexts);
                }
                if (orderGroupFile && fileRef != null && StringUtils.hasText(fileError) && parsedFileTexts.isEmpty()) {
                    DingTalkRobotAssistantService assistant = dingTalkRobotAssistantService.getObject();
                    assistant.replyPlain(webhook, fileError);
                }
                log.info("robot hold group message without @ conversationId={}", conversationId);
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
        if (shipPrivateEarly && StringUtils.hasText(conversationId)) {
            var intake = orderImportRobotHandler.tryShipIntake(conversationId, staffId, text,
                    String.join("\n", shipRawPieces), shipSpreadsheet, fileError);
            if (intake.isPresent()) {
                if (StringUtils.hasText(intake.get())) {
                    assistant.replyPlain(webhook, intake.get());
                    messageLogService.logOut(staffId, conversationId, conversationType, "",
                            intake.get(), true, "");
                }
                return;
            }
        }
        if (!StringUtils.hasText(text)) {
            if (orderGroup && mentioned && !pictures.isEmpty()) {
                if (collectOrderGroupPictures(conversationId, staffId, blank(message.getSenderNick()),
                        message.getMsgId(), message.getCreateAt(), pictureTexts, pictureRaws, true)) {
                    return;
                }
                assistant.replyPlain(webhook, StringUtils.hasText(fileError)
                        ? fileError
                        : "图片未识别出订单内容，请发清晰的订单截图后再 @ 我。");
                return;
            }
            if (fileRef != null) {
                // 下单群 @ 文件：解析入库；解析失败回一句，避免当成已收下
                if (agent == RobotAgentCode.COLLECT && "2".equals(conversationType) && mentioned) {
                    messageLogService.logIn(staffId, conversationId, conversationType, "",
                            "[file]" + blank(fileRef.fileName()));
                    if (fileBlocks > 0) {
                        orderStructuredStoreService.saveRawAndLines("COLLECT", "group_file", conversationType,
                                conversationId, staffId, message.getMsgId(), "FILE",
                                fileRef.fileName(), "[file]" + fileRef.fileName(), true);
                        return;
                    }
                    if (orderGroup) {
                        assistant.replyPlain(webhook, StringUtils.hasText(fileError)
                                ? fileError
                                : "文件未解析出订单内容，请确认是发货单或订单表后再 @ 我。");
                        return;
                    }
                    return;
                }
                if (fileBlocks > 0) {
                    if (shipPrivateEarly && shipSpreadsheet != null) {
                        replyCompletedSheet(assistant, webhook, conversationId, staffId, conversationType,
                                shipSpreadsheet, parsedFileTexts);
                    } else if (shipPrivateEarly && !parsedFileTexts.isEmpty()) {
                        replyShipCompleted(assistant, webhook, conversationId, staffId, conversationType, parsedFileTexts);
                    } else {
                        assistant.replyPlain(webhook, fileRecordedReply(conversationType, shipRobot, shipOwnsGroupImport));
                    }
                } else if (shipRobot && "2".equals(conversationType) && !shipOwnsGroupImport) {
                    assistant.replyPlain(webhook, "发货单请在与我的单聊中发送「生成发货单」。");
                } else if (erpRobot) {
                    assistant.replyRobot(webhook, OrderErpAssistRobotHandler.capabilityReply());
                } else if (!shipRobot && "1".equals(conversationType)) {
                    assistant.replyPlain(webhook, "生成发货单请在发货单机器人单聊中发送订单，并发送「生成发货单」。");
                } else {
                    assistant.replyPlain(webhook, StringUtils.hasText(fileError) ? fileError : "文件或截图未解析出订单内容。");
                }
                return;
            }
            if ("2".equals(conversationType)) {
                if (orderGroup && mentioned) {
                    OrderUnmentionedCatchService.BareAtResult caught = orderUnmentionedCatchService.collectOnBareAt(
                            conversationId, staffId, blank(message.getSenderNick()));
                    log.info("bare @ backfill cid={} staff={} collected={} note={}",
                            conversationId, staffId, caught.collected(), caught.note());
                    if (caught.collected() <= 0) {
                        log.info("bare @ collected nothing cid={} staff={}", conversationId, staffId);
                    }
                }
                return;
            } else if (shipRobot) {
                assistant.replyRobot(webhook, OrderImportRobotHandler.shipCapabilityReply());
            } else if (erpRobot) {
                assistant.replyRobot(webhook, OrderErpAssistRobotHandler.capabilityReply());
            } else {
                assistant.replyPlain(webhook,
                        "请发文字。可说：查某人闲忙 / 帮我监控一个链接 / 帮助");
            }
            return;
        }

        messageLogService.logIn(staffId, conversationId, conversationType, "", text, message.getMsgId());

        // 下单群 @「加单完毕」：有加单就出下载ERP、报单、审单，没有就说明没有。
        if (orderGroup && mentioned && OrderAddonIntent.isDoneCommand(text)) {
            String wakeCid = conversationId;
            String wakeStaff = staffId;
            String wakeType = conversationType;
            String wakeWebhook = webhook;
            String wakeRobot = robotCode;
            worker.execute(() -> {
                RobotCallContext.set(wakeRobot);
                DingTalkRobotAssistantService asst = dingTalkRobotAssistantService.getObject();
                try {
                    RobotReply reply = orderImportRobotHandler.replyAddonDone(wakeCid);
                    if (reply != null && StringUtils.hasText(reply.markdown())) {
                        asst.replyRobot(wakeWebhook, reply);
                        messageLogService.logOut(wakeStaff, wakeCid, wakeType, "",
                                reply.markdown(), true, "");
                    }
                } catch (Exception ex) {
                    log.warn("addon done failed cid={}: {}", wakeCid, ex.getMessage());
                    asst.replyPlain(wakeWebhook,
                            "处理失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
                } finally {
                    RobotCallContext.clear();
                }
            });
            return;
        }

        // 下单群 @「下载ERP / 报单 / 审单」：按本群直接回复，不把这句话当成订单收录。
        if (orderGroup && mentioned && StringUtils.hasText(OrderErpAssistRobotHandler.groupWakeAction(text))) {
            String wakeText = text;
            String wakeRobot = robotCode;
            String wakeCid = conversationId;
            String wakeStaff = staffId;
            String wakeType = conversationType;
            String wakeWebhook = webhook;
            worker.execute(() -> {
                RobotCallContext.set(wakeRobot);
                DingTalkRobotAssistantService asst = dingTalkRobotAssistantService.getObject();
                try {
                    RobotReply reply = orderErpAssistRobotHandler.replyInOrderGroup(wakeCid, wakeText);
                    if (reply != null && StringUtils.hasText(reply.markdown())) {
                        asst.replyRobot(wakeWebhook, reply);
                        messageLogService.logOut(wakeStaff, wakeCid, wakeType, "",
                                reply.markdown(), true, "");
                    }
                } catch (Exception ex) {
                    log.warn("order group wake failed cid={}: {}", wakeCid, ex.getMessage());
                    asst.replyPlain(wakeWebhook,
                            "处理失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
                } finally {
                    RobotCallContext.clear();
                }
            });
            return;
        }

        // 下单群：@ 一律当导单（文字/文件说明都入库，不进闲忙）。其它群仍只收像订单的话术。
        // 文字后面附了图片时，图片解析失败不能盖住已经写明的订单。
        boolean orderUtterance = isOrderCollectUtterance(text);
        boolean textIsOrder = orderImportService.looksLikeOrderText(text)
                || OrderWindowMerger.isCorrectionMessage(text)
                || OrderWindowMerger.looksLikeCorrection(text)
                || OrderAddonIntent.isAddonOrder(text);
        if (agent == RobotAgentCode.COLLECT && "2".equals(conversationType) && mentioned
                && (orderGroup || orderUtterance)) {
            if (orderGroup && !pictures.isEmpty() && !OrderGroupMentionCollector.isShortCommand(text)) {
                boolean gotPicture = collectOrderGroupPictures(conversationId, staffId,
                        blank(message.getSenderNick()), message.getMsgId(), message.getCreateAt(),
                        pictureTexts, pictureRaws, true);
                orderGroupMentionCollector.collectMentionedText(
                        conversationId, staffId, text, message.getMsgId(), false);
                if (!gotPicture && !textIsOrder && StringUtils.hasText(fileError)) {
                    assistant.replyPlain(webhook, fileError);
                }
                log.info("collect group picture with text cid={} gotPicture={}", conversationId, gotPicture);
                return;
            }
            if (fileBlocks > 0 || (orderGroup && StringUtils.hasText(fileError) && !textIsOrder)) {
                messageLogService.logIn(staffId, conversationId, conversationType, "", text, message.getMsgId());
                if (fileBlocks > 0) {
                    String stored = orderGroupMentionCollector.prepareMentionText(text);
                    if (StringUtils.hasText(stored) && !OrderGroupMentionCollector.isShortCommand(stored)) {
                        orderStructuredStoreService.saveRawAndLines("COLLECT", "group_file", conversationType,
                                conversationId, staffId, message.getMsgId(), "FILE",
                                fileRef == null ? "" : fileRef.fileName(), stored, true);
                        orderInboxService.collect(conversationId, staffId, stored);
                    }
                    return;
                }
                assistant.replyPlain(webhook, fileError);
                return;
            }
            boolean change = OrderWindowMerger.isCorrectionMessage(text)
                    || OrderWindowMerger.looksLikeCorrection(text);
            orderGroupMentionCollector.collectMentionedText(
                    conversationId, staffId, text, message.getMsgId(), false);
            log.info("collect silent group order cid={} orderGroup={} change={}", conversationId, orderGroup, change);
            return;
        }

        if (shipPrivateEarly && shipSpreadsheet != null && StringUtils.hasText(conversationId)) {
            replyCompletedSheet(assistant, webhook, conversationId, staffId, conversationType,
                    shipSpreadsheet, parsedFileTexts);
            return;
        }

        if (shipPrivateEarly && StringUtils.hasText(conversationId)
                && (!parsedFileTexts.isEmpty()
                || (orderImportService.looksLikeOrderText(text)
                && !OrderWindowMerger.isCorrectionMessage(text)))) {
            java.util.List<String> parts = new java.util.ArrayList<>(parsedFileTexts);
            if (orderImportService.looksLikeOrderText(text) && !OrderWindowMerger.isCorrectionMessage(text)) {
                parts.add(text.trim());
            }
            replyShipCompleted(assistant, webhook, conversationId, staffId, conversationType, parts);
            return;
        }

        String finalType = conversationType;
        String finalText = text.trim();
        String finalWebhook = webhook;
        String finalRobot = robotCode;
        worker.execute(() -> {
            RobotCallContext.set(finalRobot);
            DingTalkRobotAssistantService asst = dingTalkRobotAssistantService.getObject();
            try {
                RobotReply reply = process(finalType, conversationId, staffId, finalText, finalWebhook, finalRobot);
                if (reply != null && StringUtils.hasText(reply.markdown())) {
                    asst.replyRobot(webhook, reply);
                    messageLogService.logOut(staffId, conversationId, finalType, "",
                            reply.markdown(), true, "");
                }
            } catch (Exception ex) {
                log.warn("robot ingress failed: {}", ex.getMessage(), ex);
                asst.replyPlain(webhook,
                        "处理失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
                messageLogService.logOut(staffId, conversationId, finalType, "", "", false, ex.getMessage());
            } finally {
                RobotCallContext.clear();
            }
        });
        } finally {
            if (holdCollect) {
                orderCollectGate.end(conversationId);
            }
        }
    }

    private OrderFileIngestService.IngestResult ingestDownload(String conversationId, String msgId, String staffId,
                                                              String senderNick, FileRef file, String robotCode,
                                                              Long createAt, boolean storeParsed) {
        OrderFileIngestService.IngestResult first = orderFileIngestService.ingest(
                conversationId, msgId, staffId, senderNick, file.downloadCode(), file.fileName(),
                robotCode, createAt, storeParsed);
        if (usableIngest(first) || !StringUtils.hasText(file.altCode())) {
            return first;
        }
        OrderFileIngestService.IngestResult second = orderFileIngestService.ingest(
                conversationId, msgId + "-alt", staffId, senderNick, file.altCode(), file.fileName(),
                robotCode, createAt, storeParsed);
        return usableIngest(second) ? second : first;
    }

    private static boolean usableIngest(OrderFileIngestService.IngestResult ingested) {
        if (ingested == null) {
            return false;
        }
        if (ingested.blocks() > 0 || StringUtils.hasText(ingested.rawText())) {
            return true;
        }
        return ingested.texts() != null && ingested.texts().stream().anyMatch(StringUtils::hasText);
    }

    /**
     * 下单群 @ 小灵通 时，图片识别出的正文和文字订单走同一条收录。
     * @return 已经拿到可收录的正文
     */
    private boolean collectOrderGroupPictures(String conversationId, String staffId, String senderNick, String msgId,
                                              Long createAt, java.util.List<String> parsed,
                                              java.util.List<String> raws, boolean writeMessageLog) {
        java.util.List<String> orders = new java.util.ArrayList<>();
        if (parsed != null) {
            for (String text : parsed) {
                String body = stripFileNameLine(text);
                if (OrderFileContentParser.isStructuredOrder(body) && !orders.contains(body)) {
                    orders.add(body);
                }
            }
        }
        if (!StringUtils.hasText(conversationId) || orders.isEmpty()) {
            return false;
        }
        String id = StringUtils.hasText(msgId) ? msgId.trim() + "-img" : "img-" + System.currentTimeMillis();
        int stored = 0;
        for (int i = 0; i < orders.size(); i++) {
            String text = orders.get(i);
            String pieceId = id + "-" + i;
            orderGroupMessageStore.remember(conversationId, pieceId, staffId, senderNick, "user", text, createAt);
            orderInboxService.collectParsed(conversationId, staffId, text, pieceId);
            orderStructuredStoreService.saveRawAndLines("COLLECT", "group_image", "2",
                    conversationId, staffId, pieceId, "IMAGE", "", text, true);
            stored++;
        }
        if (writeMessageLog) {
            messageLogService.logIn(staffId, conversationId, "2", "", String.join("\n\n", orders), msgId);
        }
        log.info("collect group picture order cid={} orders={}", conversationId, stored);
        return stored > 0;
    }

    private static void rememberShipRaw(java.util.List<String> pieces, OrderFileIngestService.IngestResult ingested) {
        if (ingested == null || pieces == null) {
            return;
        }
        if (StringUtils.hasText(ingested.rawText())) {
            pieces.add(ingested.rawText().trim());
            return;
        }
        if (ingested.texts() == null) {
            return;
        }
        for (String text : ingested.texts()) {
            if (StringUtils.hasText(text)) {
                pieces.add(text.trim());
            }
        }
    }

    /** 没 @ 的下单群消息先暂存。文件下载码会过期，这里只留已经解析出的订单文本。 */
    private void holdUnmentioned(String conversationId, ChatbotMessage message, String staffId, String text,
                                 FileRef fileRef, java.util.List<String> parsedFileTexts) {
        boolean file = fileRef != null;
        String msgId = blank(message.getMsgId());
        if (!StringUtils.hasText(msgId)) {
            msgId = "unmentioned-" + System.currentTimeMillis();
        }
        orderUnmentionedCatchService.holdSeen(conversationId, msgId, staffId, blank(message.getSenderNick()),
                message.getCreateAt(), file, file ? fileRef.fileName() : "",
                parsedFileTexts, text);
    }

    /** 群标题含「下单」（当前消息或已建档群名）。 */
    private boolean isOrderGroup(String conversationId, String title) {
        if (StringUtils.hasText(title) && title.contains("下单")) {
            return true;
        }
        if (!StringUtils.hasText(conversationId)) {
            return false;
        }
        try {
            String stored = jdbc.query("""
                    SELECT title FROM robot_group_profile
                     WHERE open_conversation_id = ? AND is_active = 1
                    """, rs -> rs.next() ? rs.getString(1) : null, conversationId.trim());
            return StringUtils.hasText(stored) && stored.contains("下单");
        } catch (Exception ex) {
            log.debug("load group title for order-group check failed: {}", ex.getMessage());
            return false;
        }
    }

    private boolean isOrderCollectUtterance(String text) {
        return orderImportService.looksLikeOrderText(text)
                || OrderWindowMerger.isCorrectionMessage(text)
                || OrderWindowMerger.looksLikeCorrection(text)
                || OrderAddonIntent.isAddonOrder(text)
                || OrderImportRobotHandler.isTriggerOnly(text);
    }

    /** 发货单单聊收到 Excel：回补全后的表和可直接查看的竖屏图。解析不出表格时退回文字补全。 */
    private void replyCompletedSheet(DingTalkRobotAssistantService assistant, String webhook,
                                     String conversationId, String staffId, String conversationType,
                                     byte[] spreadsheet, java.util.List<String> fallbackTexts) {
        OrderImportRobotHandler.SheetReply sheet = orderImportRobotHandler.deliverCompletedSheet(
                staffId, spreadsheet, "");
        if (sheet == null) {
            replyShipCompleted(assistant, webhook, conversationId, staffId, conversationType, fallbackTexts);
            return;
        }
        if (StringUtils.hasText(sheet.orderText())) {
            orderInboxService.collect(conversationId, staffId, sheet.orderText());
            orderStructuredStoreService.saveRawAndLines("SHIP", "ship_dm", conversationType,
                    conversationId, staffId, "", "FILE", "", sheet.orderText(), true);
        }
        assistant.replyPlain(webhook, sheet.message());
        messageLogService.logOut(staffId, conversationId, conversationType, "",
                sheet.message(), true, "");
    }

    /** 发货单单聊：图片或文字都先解析，再补全，回可复制到下单群的正文。一条消息可含多笔。 */
    private void replyShipCompleted(DingTalkRobotAssistantService assistant, String webhook,
                                    String conversationId, String staffId, String conversationType,
                                    java.util.List<String> rawTexts) {
        OrderImportService.ShipCopy copy = orderImportService.completeMessages(rawTexts);
        if (StringUtils.hasText(copy.orderText())) {
            orderInboxService.collect(conversationId, staffId, copy.orderText());
            orderStructuredStoreService.saveRawAndLines("SHIP", "ship_dm", conversationType,
                    conversationId, staffId, "", "TEXT", "", copy.orderText(), true);
        }
        assistant.replyPlain(webhook, copy.reply());
        messageLogService.logOut(staffId, conversationId, conversationType, "",
                copy.reply(), true, "");
    }

    private static String fileRecordedReply(String conversationType, boolean shipRobot, boolean shipOwnsGroupImport) {
        if ("2".equals(conversationType) && (!shipRobot || shipOwnsGroupImport)) {
            return "已记下文件或截图中的订单。";
        }
        if (shipRobot) {
            return "已记下文件或截图中的订单。补全后的文字我会直接回给你，可复制到下单群。";
        }
        return "已记下文件或截图中的订单。生成发货单请在发货单机器人单聊中发送「生成发货单」。";
    }

    private RobotReply process(String conversationType, String conversationId, String staffId, String text,
                               String sessionWebhook, String robotCode) {
        RobotAgentCode agent = orderRobotAgentService.resolve(robotCode);
        boolean shipRobot = agent == RobotAgentCode.SHIP;
        boolean erpRobot = agent == RobotAgentCode.ERP;
        boolean group = "2".equals(conversationType);
        boolean shipOwnsGroupImport = shipRobot && orderShipRobotService.sameAsMainRobot();
        boolean shipPrivate = shipRobot && !group;
        // 群内不再支持手动「生成导入文件」交互；收集已在静默路径完成
        boolean groupImportRobot = false;
        DingTalkRobotAssistantService assistant = dingTalkRobotAssistantService.getObject();
        if (!erpRobot && !shipRobot) {
            RobotReply del = linkMonitorRobotHandler.handleDeleteCommand(text, staffId);
            if (del != null) {
                return del;
            }
            if (assistant.isLegacyCommand(text)) {
                return assistant.handleLegacyCommandAsReply(staffId, text);
            }
        }

        RobotSessionService.Session session = sessionService.getOrCreate(conversationType, conversationId, staffId);
        RobotIntentRouter.RouteResult route = intentRouter.route(session, text);
        String intent = route.intentCode();
        Long userId = findUserIdByStaff(staffId);

        if (erpRobot && group) {
            return RobotReply.text("ERP 订单助手请在单聊中使用。");
        }
        if (shipRobot && group && !shipOwnsGroupImport) {
            return RobotReply.text("发货单请在与我的单聊中发送「生成发货单」。");
        }
        if (!shipRobot && !erpRobot && !group && isShipPrivateRequest(text, intent)) {
            return RobotReply.text("生成发货单请在发货单机器人单聊中发送订单，并发送「生成发货单」。");
        }
        if (RobotProductRules.INTENT_ORDER_ERP.equals(intent)) {
            return orderErpImportRobotHandler.handle(session, text, route.utteranceType(),
                    conversationType, conversationId);
        }
        if (erpRobot && isWaitingErpFileGroup(session) && !isFreshErpAssistCommand(text)) {
            String filed = orderErpAssistRobotHandler.acceptFileGroupChoice(session, text, staffId);
            return RobotReply.text(filed);
        }
        if (erpRobot) {
            if (isWaitingErpGroup(session) && !isFreshErpAssistCommand(text)) {
                intent = StringUtils.hasText(session.intentCode())
                        ? session.intentCode()
                        : RobotProductRules.INTENT_ORDER_ERP_SNAPSHOT;
            } else {
                intent = routeErpAssistIntent(text, intent);
            }
        }
        // 发货单单聊只回答发货单能力，不进闲忙/链接
        if (shipPrivate && !isShipIntent(intent)) {
            intent = RobotProductRules.INTENT_HELP;
        }

        // 发货单单聊里的完整订单是新单：核对产品/地址并回补全正文，不走改单。
        if (shipPrivate
                && orderImportService.looksLikeOrderText(text)
                && !OrderWindowMerger.isCorrectionMessage(text)
                && intentRouter.isIntentEnabled(RobotProductRules.INTENT_ORDER_IMPORT)
                && StringUtils.hasText(conversationId)) {
            OrderImportService.ShipCopy copy = orderImportService.completeMessages(java.util.List.of(text));
            if (StringUtils.hasText(copy.orderText())) {
                orderInboxService.collect(conversationId, staffId, copy.orderText());
                orderStructuredStoreService.saveRawAndLines("SHIP", "ship_dm", conversationType,
                        conversationId, staffId, "", "TEXT", "", copy.orderText(), true);
            }
            sessionService.appendTurn(session.sessionKey(), "user", text, RobotProductRules.INTENT_ORDER_IMPORT);
            RobotReply collected = RobotReply.text(copy.reply());
            sessionService.appendTurn(session.sessionKey(), "assistant",
                    collected.markdown() == null ? "" : collected.markdown(), RobotProductRules.INTENT_ORDER_IMPORT);
            return collected;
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
            boolean correction = OrderWindowMerger.isCorrectionMessage(text)
                    || OrderWindowMerger.looksLikeCorrection(text);
            if (shipPrivate && !correction && orderImportService.looksLikeOrderText(text)) {
                OrderImportService.ShipCopy copy = orderImportService.completeMessages(java.util.List.of(text));
                if (StringUtils.hasText(copy.orderText())) {
                    orderInboxService.collect(conversationId, staffId, copy.orderText());
                    orderStructuredStoreService.saveRawAndLines("SHIP", "ship_dm", conversationType,
                            conversationId, staffId, "", "TEXT", "", copy.orderText(), true);
                }
                intent = RobotProductRules.INTENT_ORDER_IMPORT;
                sessionService.appendTurn(session.sessionKey(), "user", text, intent);
                RobotReply collected = RobotReply.text(copy.reply());
                sessionService.appendTurn(session.sessionKey(), "assistant",
                        collected.markdown() == null ? "" : collected.markdown(), intent);
                return collected;
            }
            String correctionText = correction ? orderInboxService.correctionReply(conversationId, text) : "";
            orderInboxService.collect(conversationId, staffId, text);
            intent = RobotProductRules.INTENT_ORDER_IMPORT;
            sessionService.appendTurn(session.sessionKey(), "user", text, intent);
            RobotReply collected = RobotReply.text(correction
                    ? correctionText
                    : "已记下本条订单。");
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
                reply = OrderImportRobotHandler.shipCapabilityReply();
            } else if (erpRobot) {
                reply = OrderErpAssistRobotHandler.capabilityReply();
            } else {
                reply = helpReply();
            }
        } else if (RobotProductRules.INTENT_ORDER_IMPORT.equals(intent)
                || RobotProductRules.INTENT_ORDER_SHIP_EXPORT.equals(intent)
                || RobotProductRules.INTENT_ORDER_SHIP_INGEST.equals(intent)) {
            if (shipPrivate) {
                if (orderImportService.looksLikeOrderText(text) && !OrderImportRobotHandler.isTriggerOnly(text)) {
                    orderStructuredStoreService.saveRawAndLines("SHIP", "ship_dm", conversationType,
                            conversationId, staffId, "", "TEXT", "", text, true);
                }
                reply = orderImportRobotHandler.handle(session, text, route.utteranceType(),
                        conversationType, conversationId, staffId, sessionWebhook);
            } else if (shipRobot) {
                reply = RobotReply.text("发货单请在与我的单聊中发送「生成发货单」。");
            } else if (group) {
                reply = RobotReply.text(""); // 群导单已静默；不应再走到此
            } else {
                reply = RobotReply.text("生成发货单请在发货单机器人单聊中发送「生成发货单」。");
            }
        } else if (RobotProductRules.INTENT_ORDER_ERP.equals(intent)) {
            reply = orderErpImportRobotHandler.handle(session, text, route.utteranceType(),
                    conversationType, conversationId);
        } else if (isErpAssistIntent(intent)) {
            if (group && !erpRobot && StringUtils.hasText(OrderErpAssistRobotHandler.groupWakeAction(text))) {
                reply = orderErpAssistRobotHandler.replyInOrderGroup(conversationId, text);
            } else {
                reply = orderErpAssistRobotHandler.handle(session, text, intent, staffId);
            }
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
        sb.append("\n下单群：须 @我 发送已确认订单文字/发货单文件/改单（平时不回复）。")
                .append("\n@我 发送「下载ERP」「报单」「审单」，我按本群把对应文件发回群里。报单上的产品名取企得宝当前商品。")
                .append("\n只有写明「加单」的才单独收集，没写的仍算当前时段。")
                .append("\n下午段 20:00 结束，21:00 只出下午段加单；上午段 14:00 结束，15:00 只出上午段加单。结束后这一小时里新的加单也算刚结束的那一段。")
                .append("\n@我 发送「加单完毕」：只出对应这一段的加单；没有就回复没有。")
                .append("\n发货单请在发货单机器人单聊；物流请在 ERP 订单助手单聊。")
                .append("\n其它能力请 @ 我发起；添加链接监控后请点卡片填写。")
                .append("群内添加的监控，告警会推回该群。每天 09:30 探测。");
        return RobotReply.text(sb.toString());
    }

    /** 群里只 @、未说内容时的能力提示（导单收集已静默，此处偏闲忙/链接）。 */
    private static String groupCapabilityHint() {
        return """
                本群可对我说：

                1）记录订单 / 改单
                   请 @我 发送已确认订单文字；平时不回复。
                   发货单表格请单聊发给 ERP 订单助手，本群下载、报单、审单和定时出表都会带上。
                   @我 发送「下载ERP」「报单」「审单」，我会把对应文件发回本群。
                   只有写明「加单」的才单独出表，没写的仍算当前时段。下午段 21:00 只出下午段加单，上午段 15:00 只出上午段加单。@我 发送「加单完毕」可提前要这一段；没有就回复没有。

                2）闲忙 / 链接监控
                   查闲忙、添加或查询监控链接。

                发货单请在发货单机器人单聊；ERP 下载与物流话术请在 ERP 订单助手单聊。""";
    }

    private static boolean isWaitingErpGroup(RobotSessionService.Session session) {
        return session != null && RobotProductRules.STATE_WAIT_ERP_GROUP.equals(session.state());
    }

    private static boolean isWaitingErpFileGroup(RobotSessionService.Session session) {
        return session != null && RobotProductRules.STATE_WAIT_ERP_FILE_GROUP.equals(session.state());
    }

    /** 选群过程中又说了新指令，则重新开始，不把「下载ERP」当成群名。 */
    private static boolean isFreshErpAssistCommand(String text) {
        String t = text == null ? "" : text;
        if (OrderErpAssistRobotHandler.isCapabilityQuestion(t)) {
            return true;
        }
        return t.contains("下载") || t.contains("导入表") || t.contains("订单快照") || t.contains("审单")
                || t.contains("产品汇总") || t.contains("报单") || t.contains("产品维") || t.contains("一天汇总")
                || t.contains("时段汇总") || t.contains("日汇总") || t.contains("全天汇总")
                || t.contains("物流") || t.contains("轨迹") || t.contains("快递")
                || t.contains("话术") || t.contains("回客户");
    }

    private static boolean isShipIntent(String intent) {
        return RobotProductRules.INTENT_HELP.equals(intent)
                || RobotProductRules.INTENT_ORDER_IMPORT.equals(intent)
                || RobotProductRules.INTENT_ORDER_SHIP_EXPORT.equals(intent)
                || RobotProductRules.INTENT_ORDER_SHIP_INGEST.equals(intent);
    }

    private static boolean isErpAssistIntent(String intent) {
        return RobotProductRules.INTENT_ORDER_ERP_DOWNLOAD.equals(intent)
                || RobotProductRules.INTENT_ORDER_ERP_SNAPSHOT.equals(intent)
                || RobotProductRules.INTENT_ORDER_ERP_PRODUCT_SNAPSHOT.equals(intent)
                || RobotProductRules.INTENT_ORDER_ERP_TRACE.equals(intent)
                || RobotProductRules.INTENT_ORDER_ERP_TRACE_REPLY.equals(intent);
    }

    private static String routeErpAssistIntent(String text, String fallback) {
        String t = text == null ? "" : text;
        String compact = t.replaceAll("\\s+", "");
        if (compact.contains("已核对发货单") || compact.contains("导入企得宝")
                || compact.contains("导入ERP") || compact.contains("导入erp")
                || compact.equals("已核对") || compact.equals("核对好了")) {
            return RobotProductRules.INTENT_ORDER_ERP;
        }
        if (t.contains("话术") || t.contains("回客户") || t.contains("回复客户")
                || OrderLogisticsUtteranceParser.looksLikeLogisticsUtterance(t)) {
            return RobotProductRules.INTENT_ORDER_ERP_TRACE_REPLY;
        }
        if (t.contains("物流") || t.contains("轨迹") || t.contains("快递")) {
            return RobotProductRules.INTENT_ORDER_ERP_TRACE;
        }
        if (t.contains("审单") || t.contains("订单快照")) {
            return RobotProductRules.INTENT_ORDER_ERP_SNAPSHOT;
        }
        if (t.contains("报单") || t.contains("一天汇总") || t.contains("日汇总") || t.contains("全天汇总")
                || t.contains("产品汇总") || t.contains("时段汇总") || t.contains("全日汇总")) {
            return RobotProductRules.INTENT_ORDER_ERP_PRODUCT_SNAPSHOT;
        }
        if (t.contains("汇总") && !t.contains("订单快照") && !t.contains("审单")) {
            return RobotProductRules.INTENT_ORDER_ERP_PRODUCT_SNAPSHOT;
        }
        if (t.contains("快照") && !t.contains("产品")) {
            return RobotProductRules.INTENT_ORDER_ERP_SNAPSHOT;
        }
        if (OrderErpAssistRobotHandler.isCapabilityQuestion(t)) {
            return RobotProductRules.INTENT_HELP;
        }
        if (t.contains("下载") || t.contains("导入表") || t.contains("ERP表") || "ERP".equals(compact)
                || compact.equalsIgnoreCase("下载ERP")) {
            return RobotProductRules.INTENT_ORDER_ERP_DOWNLOAD;
        }
        if (isErpAssistIntent(fallback) && !RobotProductRules.INTENT_ORDER_ERP_DOWNLOAD.equals(fallback)) {
            return fallback;
        }
        return RobotProductRules.INTENT_HELP;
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
        Object inAt = readObject(message, "getIsInAtList", "isInAtList", "getInAtList", "inAtList");
        if (Boolean.TRUE.equals(inAt)) {
            return true;
        }
        if (Boolean.FALSE.equals(inAt)) {
            return StringUtils.hasText(text) && text.contains("@");
        }
        // 无法判断时：Stream 通常只推送 @ 机器人的群消息
        return true;
    }

    private record FileRef(String downloadCode, String altCode, String fileName) {
    }

    /** 截图 / 图片消息，以及富文本里的图片。同一条里的文字 @ 和图片都要留下。 */
    static java.util.List<FileRef> extractPictures(ChatbotMessage message) {
        java.util.List<FileRef> out = new java.util.ArrayList<>();
        if (message == null) {
            return out;
        }
        String type = message.getMsgtype() == null ? "" : message.getMsgtype().trim();
        collectPictureContent(out, message.getContent(), type);
        if (message.getText() != null && message.getText() != message.getContent()) {
            collectPictureContent(out, message.getText(), type);
        }
        return out;
    }

    static java.util.List<String> pictureDownloadCodes(ChatbotMessage message) {
        java.util.List<String> codes = new java.util.ArrayList<>();
        for (FileRef ref : extractPictures(message)) {
            codes.add(ref.downloadCode());
            if (StringUtils.hasText(ref.altCode())) {
                codes.add(ref.altCode());
            }
        }
        return codes;
    }

    private static void collectPictureContent(java.util.List<FileRef> out,
                                              com.dingtalk.open.app.api.models.bot.MessageContent content,
                                              String type) {
        if (content == null) {
            return;
        }
        if ("picture".equalsIgnoreCase(type) || "image".equalsIgnoreCase(type)
                || StringUtils.hasText(content.getPictureDownloadCode())) {
            addPicture(out, content, "screenshot.png");
        }
        if (content.getRichText() == null) {
            return;
        }
        int i = 0;
        for (com.dingtalk.open.app.api.models.bot.MessageContent part : content.getRichText()) {
            if (part == null) {
                continue;
            }
            String partType = part.getType() == null ? "" : part.getType();
            boolean picture = partType.toLowerCase().contains("picture")
                    || partType.toLowerCase().contains("image")
                    || StringUtils.hasText(part.getPictureDownloadCode());
            if (!picture && !StringUtils.hasText(part.getFileName()) && !StringUtils.hasText(part.getText())) {
                picture = StringUtils.hasText(part.getDownloadCode());
            }
            if (picture) {
                addPicture(out, part, "screenshot-" + (i++) + ".png");
            }
        }
    }

    private static void addPicture(java.util.List<FileRef> out,
                                   com.dingtalk.open.app.api.models.bot.MessageContent part,
                                   String fileName) {
        String primary = StringUtils.hasText(part.getDownloadCode())
                ? part.getDownloadCode().trim() : "";
        String alt = StringUtils.hasText(part.getPictureDownloadCode())
                ? part.getPictureDownloadCode().trim() : "";
        if (!StringUtils.hasText(primary)) {
            primary = alt;
            alt = "";
        }
        if (primary.equals(alt)) {
            alt = "";
        }
        if (!StringUtils.hasText(primary)) {
            return;
        }
        for (FileRef existing : out) {
            if (primary.equals(existing.downloadCode()) || primary.equals(existing.altCode())) {
                return;
            }
        }
        out.add(new FileRef(primary, alt, fileName));
    }

    /** 识别结果优先用已经拆开的订单块；没有块时用图片原文，去掉文件名行。 */
    static String recognizedOrderBody(java.util.List<String> parsed, java.util.List<String> raws) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        appendRecognized(parts, parsed);
        if (parts.isEmpty()) {
            appendRecognized(parts, raws);
        }
        return String.join("\n\n", parts).trim();
    }

    private static void appendRecognized(java.util.List<String> parts, java.util.List<String> texts) {
        if (texts == null) {
            return;
        }
        for (String text : texts) {
            String body = stripFileNameLine(text);
            if (StringUtils.hasText(body) && !parts.contains(body)) {
                parts.add(body);
            }
        }
    }

    private static String stripFileNameLine(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        String body = text.trim();
        if (body.startsWith("文件名：")) {
            int nl = body.indexOf('\n');
            body = nl >= 0 ? body.substring(nl + 1).trim() : "";
        }
        return body;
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
        return new FileRef(downloadCode.trim(), "", name == null ? "" : name.trim());
    }

    private static String recallType(ChatbotMessage message) {
        if (message == null || message.getContent() == null) {
            return "";
        }
        String unknown = message.getContent().getUnknownMsgType();
        String type = message.getContent().getType();
        return (unknown == null ? "" : unknown) + " " + (type == null ? "" : type);
    }

    private static String extractText(ChatbotMessage message) {
        if (message == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        appendContentText(sb, message.getText());
        appendContentText(sb, message.getContent());
        return sb.toString();
    }

    /** 纯文本和富文本里的文字都要。图片块没有文字，不能把整条消息当成空文件。 */
    private static void appendContentText(StringBuilder sb, Object node) {
        if (node == null) {
            return;
        }
        appendPiece(sb, invokeString(node, "getContent"));
        Object parts = invoke(node, "getRichText");
        if (!(parts instanceof java.util.List<?> list)) {
            return;
        }
        for (Object part : list) {
            if (part == null) {
                continue;
            }
            String piece = invokeString(part, "getText");
            if (!StringUtils.hasText(piece)) {
                piece = invokeString(part, "getContent");
            }
            if (!StringUtils.hasText(piece)) {
                continue;
            }
            String code = invokeString(part, "getDownloadCode");
            if (!StringUtils.hasText(code)) {
                code = invokeString(part, "getPictureDownloadCode");
            }
            if (StringUtils.hasText(code) && piece.trim().equals(code.trim())) {
                continue;
            }
            appendPiece(sb, piece);
        }
    }

    private static void appendPiece(StringBuilder sb, String piece) {
        if (!StringUtils.hasText(piece)) {
            return;
        }
        String text = piece.trim();
        if (sb.indexOf(text) >= 0) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append('\n');
        }
        sb.append(text);
    }

    private static String invokeString(Object target, String getter) {
        Object value = invoke(target, getter);
        return value == null ? "" : String.valueOf(value);
    }

    private static Object invoke(Object target, String getter) {
        if (target == null || !StringUtils.hasText(getter)) {
            return null;
        }
        try {
            return target.getClass().getMethod(getter).invoke(target);
        } catch (Exception ignored) {
            return null;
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
