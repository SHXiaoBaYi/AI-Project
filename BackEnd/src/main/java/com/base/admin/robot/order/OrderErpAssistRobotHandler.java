package com.base.admin.robot.order;

import com.base.admin.domain.vo.OnlineKfDebaoTraceVO;
import com.base.admin.domain.vo.RobotOrderDebaoLookupVO;
import com.base.admin.robot.RobotReply;
import com.base.admin.robot.RobotSessionService;
import com.base.admin.robot.RobotProductRules;
import com.base.admin.service.DebaoAppService;
import com.base.admin.service.DebaoPopClient;
import com.base.admin.service.DingTalkCalendarClient;
import com.base.admin.service.FileStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ERP 订单助手：下载导入表、产品汇总快照、物流查询与 AI 话术。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderErpAssistRobotHandler {

    private static final Pattern MOBILE = Pattern.compile("1\\d{10}");

    private final RobotSessionService sessionService;
    private final OrderErpFileStore erpFileStore;
    private final OrderImportConfigService configService;
    private final OrderImportService orderImportService;
    private final OrderProductSummaryService productSummaryService;
    private final OrderSnapshotService orderSnapshotService;
    private final OrderStructuredStoreService structuredStoreService;
    private final OrderInboxService orderInboxService;
    private final OrderGroupMessageStore groupMessageStore;
    private final DebaoAppService debaoAppService;
    private final DebaoPopClient debaoPopClient;
    private final OrderTraceReplyAiAssist traceReplyAiAssist;
    private final OrderTextParser textParser;
    private final ObjectProvider<DingTalkCalendarClient> dingTalkCalendarClient;
    private final FileStorageService fileStorageService;
    private final JdbcTemplate jdbc;
    private final OrderCollectGate collectGate;

    public RobotReply handle(RobotSessionService.Session session, String text, String intentCode,
                             String staffId) {
        String t = text == null ? "" : text.trim();
        if ("取消".equals(t) || "算了".equals(t)) {
            sessionService.clear(session.sessionKey());
            return RobotReply.text("已退出。");
        }
        if (isCapabilityQuestion(t)) {
            sessionService.clear(session.sessionKey());
            return capabilityReply();
        }
        if (RobotProductRules.STATE_WAIT_ERP_GROUP.equals(session.state())) {
            return onGroupPicked(session, t, staffId);
        }
        if (RobotProductRules.INTENT_ORDER_ERP_DOWNLOAD.equals(intentCode)
                || t.contains("下载") || t.contains("导入表") || t.contains("ERP表") || t.contains("导出")) {
            return askGroup(session, "download", false, RobotProductRules.INTENT_ORDER_ERP_DOWNLOAD);
        }
        if (RobotProductRules.INTENT_ORDER_ERP_PRODUCT_SNAPSHOT.equals(intentCode)
                || t.contains("报单") || t.contains("产品汇总") || t.contains("时段汇总")
                || isDailyProductSummaryRequest(t)
                || (t.contains("汇总") && !t.contains("订单快照") && !t.contains("审单"))) {
            // 报单先当前时段，没有再用上一段。只有明确说一天/全天才出业务日。
            boolean daily = isDailyProductSummaryRequest(t) || t.contains("一天") || t.contains("全日")
                    || t.contains("全天") || t.contains("日汇总") || t.contains("总的");
            return askGroup(session, "product", daily, RobotProductRules.INTENT_ORDER_ERP_PRODUCT_SNAPSHOT);
        }
        if (RobotProductRules.INTENT_ORDER_ERP_SNAPSHOT.equals(intentCode)
                || t.contains("审单") || t.contains("订单快照")) {
            return askGroup(session, "snapshot", false, RobotProductRules.INTENT_ORDER_ERP_SNAPSHOT);
        }
        if (RobotProductRules.INTENT_ORDER_ERP_TRACE_REPLY.equals(intentCode)
                || t.contains("话术") || t.contains("回客户") || t.contains("回复客户")
                || OrderLogisticsUtteranceParser.looksLikeLogisticsUtterance(t)) {
            return traceWithReply(staffId, t, true);
        }
        if (RobotProductRules.INTENT_ORDER_ERP_TRACE.equals(intentCode)
                || t.contains("物流") || t.contains("轨迹") || t.contains("快递")) {
            return traceWithReply(staffId, t, t.contains("话术") || t.contains("回客户")
                    || OrderLogisticsUtteranceParser.looksLikeLogisticsUtterance(t));
        }
        return capabilityReply();
    }

    public static boolean isCapabilityQuestion(String text) {
        String t = text == null ? "" : text.replaceAll("\\s+", "");
        if (!StringUtils.hasText(t)) {
            return false;
        }
        String lower = t.toLowerCase();
        return "帮助".equals(t) || "菜单".equals(t) || "功能".equals(t) || "help".equals(lower)
                || t.contains("你能做") || t.contains("你会什么") || t.contains("你会啥") || t.contains("你会做")
                || t.contains("能干啥") || t.contains("能做什么") || t.contains("有什么功能")
                || t.contains("做什么") || t.contains("做啥") || t.contains("什么功能") || t.contains("哪些功能")
                || t.contains("怎么用") || t.contains("怎么使用") || t.contains("如何使用") || t.contains("使用说明")
                || t.contains("使用方法") || t.contains("有啥用") || t.contains("介绍一下") || t.contains("说下功能");
    }

    public static RobotReply capabilityReply() {
        return RobotReply.text("""
                我是 ERP 订单助手，只在单聊使用。

                【能做什么】
                1）下载 ERP 导入表（精品门店；有冷鲜再加冷鲜顺丰）
                2）报单 — 产品汇总，先当前时段，没有再用上一段（说「一天报单」则出业务日）
                3）审单 — 同样先当前时段，聊天里直接看图
                4）查物流 — 按收件手机号查轨迹
                5）物流话术 — 粘贴跟单话术（含 SO 单号），查企得宝后给可对客回复

                【建议怎么用】
                · 先说意图，例如：「下载ERP」「报单」「审单」「查物流 13800138000」
                · 需要选群时，会列出下单群；回复序号、群名或「全部」即可
                · 群名对不上不会代选，可再发一次「帮助」看菜单
                · 下载 ERP、报单、审单都先用当前时段；当前没有再用上一段
                · 发货单表格直接发到本单聊，我会解析并归入下单群
                · 下单群里 @小灵通 发送「下载ERP」「报单」「审单」，直接发到本群
                · 下单群到点自动出表时，单聊归入的这些订单同样计入

                也可直接发：帮助 / 菜单""");
    }

    /**
     * 下单群 @小灵通 的短指令。空串表示这不是下载 / 报单 / 审单，仍按订单收录。
     * 只认较短的一句，避免订单正文里偶然出现这几个字被当成指令。
     */
    public static String groupWakeAction(String text) {
        String compact = text == null ? "" : text.replaceAll("\\s+", "");
        if (!StringUtils.hasText(compact) || compact.length() > 24) {
            return "";
        }
        String lower = compact.toLowerCase(java.util.Locale.ROOT);
        if (compact.contains("审单") || compact.contains("订单快照")) {
            return "snapshot";
        }
        if (compact.contains("报单") || compact.contains("产品汇总") || compact.contains("时段汇总")
                || compact.contains("一天汇总") || compact.contains("日汇总") || compact.contains("全天汇总")
                || compact.contains("全日汇总")) {
            return "product";
        }
        if (lower.contains("下载erp") || compact.contains("导出导入表") || compact.contains("下载导入表")
                || compact.contains("ERP表")) {
            return "download";
        }
        return "";
    }

    /** 报单先当前时段。只有一天、全天、日汇总才出业务日。 */
    public static boolean groupWakeDaily(String text) {
        if (text == null) {
            return false;
        }
        return text.contains("一天") || text.contains("全日") || text.contains("全天")
                || text.contains("日汇总") || text.contains("总的");
    }

    /** 下单群 @小灵通：按本群直接回复，不再让人选群，文件发回这个群。 */
    public RobotReply replyInOrderGroup(String conversationId, String text) {
        String action = groupWakeAction(text);
        if (!StringUtils.hasText(conversationId) || !StringUtils.hasText(action)) {
            return RobotReply.text("请 @我 发送：下载ERP、报单，或审单。");
        }
        collectGate.await(conversationId);
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null) {
            return RobotReply.text("钉钉未配置，发不出文件。");
        }
        List<String> cids = List.of(conversationId.trim());
        if ("download".equals(action)) {
            return downloadIntoGroup(client, conversationId.trim());
        }
        if ("product".equals(action)) {
            return productIntoGroup(client, conversationId.trim(), groupWakeDaily(text));
        }
        return snapshotIntoGroup(client, cids);
    }

    private RobotReply downloadIntoGroup(DingTalkCalendarClient client, String conversationId) {
        try {
            OrderImportService.PeriodGeneration gen = orderImportService.generateForCollectedPeriod(conversationId);
            OrderImportService.GeneratedFiles files = gen.files();
            if (files.batch().getLines().isEmpty()) {
                return RobotReply.text("本群当前时段和上个时段都没有已记录的订单。");
            }
            String gap = OrderImportService.exportGapHint(files.batch(), OrderImportService.ExportKind.ERP);
            if (!files.hasBoutique() && !files.hasCold()) {
                return RobotReply.text(StringUtils.hasText(gap)
                        ? gap
                        : "本群当前时段和上个时段都没有可导入的订单。");
            }
            if (erpFileStore != null) {
                erpFileStore.save(conversationId,
                        files.hasBoutique() ? files.boutiqueErp() : null,
                        files.hasCold() ? files.coldErp() : null);
            }
            String which = gen.fromCurrent() ? "当前时段" : "上个时段";
            StringBuilder fail = new StringBuilder();
            int sent = 0;
            Path dir = Files.createTempDirectory("erp-group-");
            try {
                if (files.hasBoutique()) {
                    Path f = dir.resolve("ERP-精品门店订单导入表格.xls");
                    Files.write(f, files.boutiqueErp());
                    var r = client.sendRobotGroupFile(conversationId, f, "ERP-精品门店订单导入表格.xls");
                    if (r.success()) {
                        sent++;
                    } else {
                        fail.append("精品导入表：").append(r.message()).append("；");
                    }
                }
                if (files.hasCold()) {
                    Path f = dir.resolve("ERP-冷鲜顺丰导入表格.xls");
                    Files.write(f, files.coldErp());
                    var r = client.sendRobotGroupFile(conversationId, f, "ERP-冷鲜顺丰导入表格.xls");
                    if (r.success()) {
                        sent++;
                    } else {
                        fail.append("冷鲜导入表：").append(r.message()).append("；");
                    }
                }
            } finally {
                deleteDir(dir);
            }
            if (sent == 0) {
                return RobotReply.text("ERP 导入表没有发到群里。" + fail + gapSuffix(gap));
            }
            return RobotReply.text("已把" + which + "的 ERP 导入表发到本群。"
                    + (fail.isEmpty() ? "" : "\n" + fail)
                    + gapSuffix(gap));
        } catch (Exception ex) {
            log.warn("group download erp failed cid={}: {}", conversationId, ex.getMessage());
            return RobotReply.text("下载 ERP 失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    private RobotReply productIntoGroup(DingTalkCalendarClient client, String conversationId, boolean daily) {
        try {
            Collected collected = collectGroupBatches(List.of(conversationId), daily);
            OrderBatch batch = collected.batch();
            if (batch.getLines().isEmpty()) {
                return RobotReply.text(daily
                        ? "本群暂无报单。请确认这个群已经收录了订单。"
                        : "本群当前时段和上个时段都没有已记录的订单。");
            }
            String bizDate = daily ? collected.day().toString()
                    : (collected.range() == null ? collected.day().toString()
                    : OrderShipPeriod.tradeDate(collected.range()).toString());
            String periodCode = daily ? "DAY"
                    : (collected.range() == null ? "" : collected.range().code());
            OrderProductSummaryService.Files product = productSummaryService.build(batch, bizDate, periodCode);
            String imageNote = sendGroupPicture(client, conversationId, product.png(), "报单.png");
            String excelNote = "";
            if (product.excel() != null && product.excel().length > 0) {
                excelNote = sendGroupBytes(client, conversationId, product.excel(),
                        productSummaryService.excelFileName(product.sheet().periodLabel()).replace("产品汇总", "报单"));
            }
            String when = daily ? collected.day().toString() : periodHint(collected);
            String gap = OrderImportService.exportGapHint(batch, OrderImportService.ExportKind.REPORT);
            return RobotReply.text((daily ? "一天报单" : "报单") + "（" + when + "）已发到本群。"
                    + imageNote + excelNote + gapSuffix(gap));
        } catch (Exception ex) {
            log.warn("group 报单 failed cid={}: {}", conversationId, ex.getMessage());
            return RobotReply.text("报单失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    private RobotReply snapshotIntoGroup(DingTalkCalendarClient client, List<String> cids) {
        String conversationId = cids.get(0);
        try {
            Collected collected = collectGroupBatches(cids, false);
            OrderBatch batch = collected.batch();
            if (batch.getLines().isEmpty()) {
                return RobotReply.text("本群当前时段和上个时段都没有已记录的订单。");
            }
            String bizDate = collected.range() == null
                    ? OrderShipPeriod.businessDayOf(java.time.LocalDateTime.now(OrderPeriodExportScheduler.ZONE)).toString()
                    : OrderShipPeriod.tradeDate(collected.range()).toString();
            String periodCode = collected.range() == null ? "" : collected.range().code();
            OrderSnapshotService.Files snap = orderSnapshotService.build(batch, bizDate, periodCode);
            String imageNote = sendGroupPicture(client, conversationId, snap.png(), "审单.png");
            String gap = OrderImportService.exportGapHint(batch, OrderImportService.ExportKind.REVIEW);
            return RobotReply.text("审单（" + periodHint(collected) + "）已发到本群。" + imageNote + gapSuffix(gap));
        } catch (Exception ex) {
            log.warn("group 审单 failed cid={}: {}", conversationId, ex.getMessage());
            return RobotReply.text("审单失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    private String sendGroupPicture(DingTalkCalendarClient client, String conversationId, byte[] png, String fileName)
            throws Exception {
        if (png == null || png.length == 0) {
            return "";
        }
        String url = fileStorageService.saveRobotViewPng(png);
        var image = client.sendRobotGroupImage(conversationId, url);
        if (image.success()) {
            return "";
        }
        String fileNote = sendGroupBytes(client, conversationId, png, fileName);
        if (fileNote.startsWith("\n文件发送失败")) {
            return "\n图片发送失败：" + image.message();
        }
        return fileNote;
    }

    private String sendGroupBytes(DingTalkCalendarClient client, String conversationId, byte[] bytes, String fileName)
            throws Exception {
        Path dir = Files.createTempDirectory("erp-group-file-");
        try {
            Path file = dir.resolve(fileName);
            Files.write(file, bytes);
            var sent = client.sendRobotGroupFile(conversationId, file, fileName);
            return sent.success() ? "" : "\n文件发送失败：" + sent.message();
        } finally {
            deleteDir(dir);
        }
    }

    private static void deleteDir(Path dir) {
        if (dir == null) {
            return;
        }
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

    /**
     * 单聊发来的发货单已解析成订单正文。归入下单群的收件箱，下载 ERP、报单、审单和群定时出表都读这里。
     * 只有一个下单群时直接归入；有多个时让发送人指定群。
     */
    public String acceptPrivateSheet(RobotSessionService.Session session, String staffId, String senderNick,
                                     String fileName, String msgId, List<String> texts, String error) {
        List<String> orders = texts == null ? List.of() : texts.stream().filter(StringUtils::hasText).toList();
        if (orders.isEmpty()) {
            return StringUtils.hasText(error) ? error : "文件未解析出订单内容。";
        }
        List<Map<String, Object>> groups = configService.listMatchedGroups("下单");
        List<String> cids = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        for (Map<String, Object> g : groups) {
            String cid = str(g.get("open_conversation_id"));
            if (!StringUtils.hasText(cid)) {
                continue;
            }
            cids.add(cid);
            String title = str(g.get("title"));
            titles.add(StringUtils.hasText(title) ? title : "未命名下单群");
        }
        String shown = StringUtils.hasText(fileName) ? fileName.trim() : "发货单";
        if (cids.isEmpty()) {
            return "发货单「" + shown + "」解析出 " + orders.size()
                    + " 条订单，但还没有名称里带「下单」的群，无法归入。请先让小灵通进下单群。";
        }
        if (cids.size() == 1) {
            int n = fileIntoGroup(cids.get(0), staffId, senderNick, shown, msgId, orders);
            if (session != null) {
                sessionService.clear(session.sessionKey());
            }
            return filedReply(shown, n, titles.get(0));
        }
        Map<String, Object> slots = new HashMap<>();
        if (session != null && session.slots() != null && session.slots().get(RobotProductRules.SLOT_HISTORY) != null) {
            slots.put(RobotProductRules.SLOT_HISTORY, session.slots().get(RobotProductRules.SLOT_HISTORY));
        }
        slots.put("erpFileTexts", orders);
        slots.put("erpFileName", shown);
        slots.put("erpFileMsgId", msgId == null ? "" : msgId);
        slots.put("erpFileNick", senderNick == null ? "" : senderNick);
        slots.put("erpCids", cids);
        slots.put("erpTitles", titles);
        if (session != null) {
            sessionService.save(session.sessionKey(), RobotProductRules.STATE_WAIT_ERP_FILE_GROUP,
                    RobotProductRules.INTENT_ORDER_ERP_DOWNLOAD, slots);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("发货单「").append(shown).append("」解析出 ").append(orders.size())
                .append(" 条订单。归入哪个下单群？\n");
        for (int i = 0; i < titles.size(); i++) {
            sb.append(i + 1).append("）").append(titles.get(i)).append('\n');
        }
        sb.append("回复序号或群名。");
        return sb.toString();
    }

    /** 多下单群时，发送人选定群后再入库。 */
    public String acceptFileGroupChoice(RobotSessionService.Session session, String text, String staffId) {
        Map<String, Object> slots = session == null || session.slots() == null ? Map.of() : session.slots();
        List<String> cids = stringList(slots.get("erpCids"));
        List<String> titles = stringList(slots.get("erpTitles"));
        List<String> orders = stringList(slots.get("erpFileTexts"));
        if (cids.isEmpty() || titles.size() != cids.size() || orders.isEmpty()) {
            if (session != null) {
                sessionService.clear(session.sessionKey());
            }
            return "这份发货单已失效，请再发一次表格。";
        }
        int pick = pickGroupChoice(text, titles);
        if (pick < 0) {
            return "请指定一个下单群，回复序号或群名。\n" + fileGroupMenu(titles);
        }
        String name = str(slots.get("erpFileName"));
        String msgId = str(slots.get("erpFileMsgId"));
        String nick = str(slots.get("erpFileNick"));
        int n = fileIntoGroup(cids.get(pick), staffId, nick, name, msgId, orders);
        sessionService.clear(session.sessionKey());
        return filedReply(name, n, titles.get(pick));
    }

    private static String fileGroupMenu(List<String> titles) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < titles.size(); i++) {
            sb.append(i + 1).append("）").append(titles.get(i)).append('\n');
        }
        return sb.toString().trim();
    }

    private static String filedReply(String fileName, int count, String groupTitle) {
        return "已记下发货单「" + fileName + "」里的 " + count + " 条订单，归入「" + groupTitle
                + "」。下载ERP、报单、审单，以及该群定时出表，都会带上这些单。";
    }

    private int fileIntoGroup(String groupCid, String staffId, String senderNick, String fileName,
                              String msgId, List<String> orders) {
        String nick = senderNick == null ? "" : senderNick;
        String mid = StringUtils.hasText(msgId) ? msgId.trim() : "erp-file";
        int n = 0;
        for (int i = 0; i < orders.size(); i++) {
            String text = orders.get(i);
            if (!StringUtils.hasText(text)) {
                continue;
            }
            String id = mid + "-" + i;
            groupMessageStore.remember(groupCid, id, staffId, nick, "user", text, System.currentTimeMillis());
            orderInboxService.collectParsed(groupCid, staffId, text);
            structuredStoreService.saveRawAndLines("ERP", "erp_dm_file", "2",
                    groupCid, staffId, id, "FILE", fileName, text, true);
            n++;
        }
        log.info("erp private sheet filed group={} file={} lines={}", groupCid, fileName, n);
        return n;
    }

    private RobotReply askGroup(RobotSessionService.Session session, String action, boolean daily,
                                 String intentCode) {
        List<Map<String, Object>> groups = "download".equals(action)
                ? configService.listRuleMatchedGroupsWithMessages()
                : configService.listMatchedGroupsWithMessages("下单");
        List<String> cids = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        for (Map<String, Object> g : groups) {
            String cid = str(g.get("open_conversation_id"));
            if (!StringUtils.hasText(cid)) {
                continue;
            }
            cids.add(cid);
            String title = str(g.get("title"));
            titles.add(StringUtils.hasText(title) ? title : "未命名下单群");
        }
        if (cids.isEmpty()) {
            if ("download".equals(action)) {
                return RobotReply.text("还没有符合导单规则、且已有订单的群。请先在规则对应的下单群 @小灵通发订单。");
            }
            return RobotReply.text("还没有收集到订单消息的下单群。请先在下单群 @小灵通发订单。");
        }
        Map<String, Object> slots = new HashMap<>();
        if (session.slots() != null && session.slots().get(RobotProductRules.SLOT_HISTORY) != null) {
            slots.put(RobotProductRules.SLOT_HISTORY, session.slots().get(RobotProductRules.SLOT_HISTORY));
        }
        slots.put("erpAction", action);
        slots.put("erpDaily", daily);
        slots.put("erpCids", cids);
        slots.put("erpTitles", titles);
        sessionService.save(session.sessionKey(), RobotProductRules.STATE_WAIT_ERP_GROUP, intentCode, slots);
        return RobotReply.text(groupMenu(action, daily, titles));
    }

    private RobotReply onGroupPicked(RobotSessionService.Session session, String text, String staffId) {
        Map<String, Object> slots = session.slots() == null ? Map.of() : session.slots();
        List<String> cids = stringList(slots.get("erpCids"));
        List<String> titles = stringList(slots.get("erpTitles"));
        String action = str(slots.get("erpAction"));
        boolean daily = Boolean.TRUE.equals(slots.get("erpDaily")) || "true".equalsIgnoreCase(str(slots.get("erpDaily")));
        if (cids.isEmpty() || titles.size() != cids.size()) {
            sessionService.clear(session.sessionKey());
            return RobotReply.text("选群已失效，请重新说：下载ERP / 审单 / 报单。");
        }
        int pick = pickGroupChoice(text, titles);
        if (pick == -2) {
            return RobotReply.text("没有对上群名。\n" + groupMenu(action, daily, titles));
        }
        List<String> useCids = new ArrayList<>();
        List<String> useTitles = new ArrayList<>();
        if (pick < 0) {
            useCids.addAll(cids);
            useTitles.addAll(titles);
        } else {
            useCids.add(cids.get(pick));
            useTitles.add(titles.get(pick));
        }
        sessionService.clear(session.sessionKey());
        String scope = pick < 0 ? "全部下单群" : useTitles.get(0);
        if ("download".equals(action)) {
            return downloadGroups(staffId, useCids, useTitles);
        }
        if ("product".equals(action)) {
            return sendProductSummary(staffId, daily, useCids, useTitles, scope);
        }
        return sendOrderSnapshot(staffId, useCids, useTitles, scope);
    }

    static int pickGroupChoice(String text, List<String> titles) {
        String t = text == null ? "" : text.trim();
        String compact = t.replace(" ", "");
        if (compact.equals("全部") || compact.equals("所有") || compact.equals("全部群")
                || compact.equals("所有群") || compact.equalsIgnoreCase("all") || compact.equals("0")) {
            return -1;
        }
        if (compact.matches("\\d+")) {
            int n = Integer.parseInt(compact);
            if (n >= 1 && n <= titles.size()) {
                return n - 1;
            }
            return -2;
        }
        int hit = -1;
        for (int i = 0; i < titles.size(); i++) {
            String title = titles.get(i) == null ? "" : titles.get(i).trim();
            if (!StringUtils.hasText(title)) {
                continue;
            }
            if (title.equals(t) || (t.length() >= 2 && title.contains(t))) {
                if (hit >= 0) {
                    return -2;
                }
                hit = i;
            }
        }
        return hit >= 0 ? hit : -2;
    }

    private static String groupMenu(String action, boolean daily, List<String> titles) {
        String head = switch (action) {
            case "download" -> "符合导单规则的群，选一个下载 ERP：";
            case "product" -> "有订单消息的下单群，选一个看" + (daily ? "一天报单" : "报单") + "：";
            default -> "有订单消息的下单群，选一个看审单：";
        };
        String all = "download".equals(action) ? "全部）下面这些群各发一份" : "全部）下面这些群合成一份";
        StringBuilder sb = new StringBuilder(head).append('\n');
        for (int i = 0; i < titles.size(); i++) {
            sb.append(i + 1).append("）").append(titles.get(i)).append('\n');
        }
        sb.append(all).append("\n回复序号、群名，或「全部」。");
        return sb.toString();
    }

    private RobotReply sendOrderSnapshot(String staffId, List<String> cids, List<String> titles, String scope) {
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null) {
            return RobotReply.text("钉钉未配置，无法发送订单快照。");
        }
        try {
            Collected collected = collectGroupBatches(cids, false);
            OrderBatch batch = collected.batch();
            if (batch.getLines().isEmpty()) {
                return RobotReply.text(scope + " 当前时段和上个时段都没有已记录的订单。");
            }
            String bizDate = collected.range() == null
                    ? OrderShipPeriod.businessDayOf(java.time.LocalDateTime.now(OrderPeriodExportScheduler.ZONE)).toString()
                    : OrderShipPeriod.tradeDate(collected.range()).toString();
            String periodCode = collected.range() == null ? "" : collected.range().code();
            OrderSnapshotService.Files snap = orderSnapshotService.build(batch, bizDate, periodCode);
            String url = fileStorageService.saveRobotViewPng(snap.png());
            var sent = client.sendRobotPrivateImage(staffId, url);
            if (!sent.success()) {
                return RobotReply.text("订单快照图片发送失败：" + sent.message());
            }
            String gap = OrderImportService.exportGapHint(batch, OrderImportService.ExportKind.REVIEW);
            return RobotReply.text("订单快照（" + scope + "，" + periodHint(collected) + "）已发到本单聊，图片可直接查看。"
                    + gapSuffix(gap));
        } catch (Exception ex) {
            log.warn("send order snapshot image failed: {}", ex.getMessage(), ex);
            return RobotReply.text("发送订单快照失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    private static boolean isDailyProductSummaryRequest(String t) {
        if (!StringUtils.hasText(t)) {
            return false;
        }
        return t.contains("一天汇总") || t.contains("日汇总") || t.contains("全日汇总")
                || t.contains("全天汇总") || t.contains("一天的汇总") || "总的".equals(t.trim())
                || t.contains("出一份总的") || t.contains("出一份一天");
    }

    private RobotReply sendProductSummary(String staffId, boolean daily, List<String> cids, List<String> titles,
                                          String scope) {
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null) {
            return RobotReply.text("钉钉未配置，无法发送产品汇总。");
        }
        try {
            Collected collected = collectGroupBatches(cids, daily);
            OrderBatch batch = collected.batch();
            if (batch.getLines().isEmpty()) {
                return RobotReply.text(scope + (daily
                        ? " 暂无一天汇总。请确认该下单群已有订单。"
                        : " 当前时段和上个时段都没有已记录的订单。"));
            }
            String bizDate;
            String periodCode;
            if (daily) {
                bizDate = collected.day().toString();
                periodCode = "DAY";
            } else if (collected.range() != null) {
                bizDate = OrderShipPeriod.tradeDate(collected.range()).toString();
                periodCode = collected.range().code();
            } else {
                bizDate = collected.day().toString();
                periodCode = "";
            }
            OrderProductSummaryService.Files product = productSummaryService.build(batch, bizDate, periodCode);
            String url = fileStorageService.saveRobotViewPng(product.png());
            var image = client.sendRobotPrivateImage(staffId, url);
            if (!image.success()) {
                return RobotReply.text("产品汇总图片发送失败：" + image.message());
            }
            String excelNote = "";
            if (product.excel() != null && product.excel().length > 0) {
                Path dir = Files.createTempDirectory("erp-product-");
                String name = productSummaryService.excelFileName(product.sheet().periodLabel());
                Path f = dir.resolve(name);
                Files.write(f, product.excel());
                var file = client.sendRobotPrivateFile(staffId, f, scope + "-" + name);
                excelNote = file.success() ? "明细 Excel 也发到本单聊了。" : "明细 Excel 发送失败：" + file.message();
            }
            String when = daily ? collected.day().toString() : periodHint(collected);
            String gap = OrderImportService.exportGapHint(batch, OrderImportService.ExportKind.REPORT);
            return RobotReply.text((daily ? "一天报单" : "报单")
                    + "（" + scope + "，" + when + "）已发到本单聊，图片可直接查看。"
                    + (excelNote.isEmpty() ? "" : "\n" + excelNote)
                    + gapSuffix(gap));
        } catch (Exception ex) {
            log.warn("send product summary image failed: {}", ex.getMessage(), ex);
            return RobotReply.text("发送产品汇总失败：" + (ex.getMessage() == null ? "请稍后重试" : ex.getMessage()));
        }
    }

    private record Collected(OrderBatch batch, LocalDate day, OrderShipPeriod.Range range, String when) {
        private Collected(OrderBatch batch, LocalDate day) {
            this(batch, day, null, "");
        }
    }

    private static String gapSuffix(String gap) {
        return StringUtils.hasText(gap) ? "\n" + gap.trim() : "";
    }

    private static String periodHint(Collected collected) {
        if (collected == null || !StringUtils.hasText(collected.when())) {
            return "当前时段";
        }
        return collected.when();
    }

    /** daily=false：各群先当前时段，没有订单再用上一段。daily=true：当前业务日，空则上一业务日。 */
    private Collected collectGroupBatches(List<String> cids, boolean daily) throws Exception {
        collectGate.awaitAll(cids);
        List<OrderBatch> parts = new ArrayList<>();
        LocalDate day = OrderShipPeriod.businessDayOf(java.time.LocalDateTime.now(OrderPeriodExportScheduler.ZONE));
        if (!daily) {
            OrderShipPeriod.Range range = null;
            boolean sawCurrent = false;
            boolean sawPrevious = false;
            for (String cid : cids) {
                OrderImportService.PeriodGeneration gen = orderImportService.generateForCollectedPeriod(cid);
                if (gen.files().batch().getLines().isEmpty()) {
                    continue;
                }
                parts.add(gen.files().batch());
                if (range == null) {
                    range = gen.range();
                }
                if (gen.fromCurrent()) {
                    sawCurrent = true;
                } else {
                    sawPrevious = true;
                }
            }
            String when = sawCurrent && sawPrevious ? "当前时段或上个时段"
                    : sawPrevious ? "上个时段" : "当前时段";
            return new Collected(OrderTextAiAssist.merge(parts), day, range, when);
        }
        parts = batchesForDay(cids, day);
        if (parts.isEmpty()) {
            day = day.minusDays(1);
            parts = batchesForDay(cids, day);
        }
        return new Collected(OrderTextAiAssist.merge(parts), day);
    }

    private List<OrderBatch> batchesForDay(List<String> cids, LocalDate day) throws Exception {
        List<OrderBatch> parts = new ArrayList<>();
        for (String cid : cids) {
            OrderImportService.GeneratedFiles generated = orderImportService.generateForGroupDay(cid, day);
            if (!generated.batch().getLines().isEmpty()) {
                parts.add(generated.batch());
            }
        }
        return parts;
    }

    private RobotReply downloadGroups(String staffId, List<String> cids, List<String> titles) {
        collectGate.awaitAll(cids);
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null) {
            return RobotReply.text("钉钉未配置，无法发送 ERP 导入表。");
        }
        int sent = 0;
        StringBuilder detail = new StringBuilder();
        for (int i = 0; i < cids.size(); i++) {
            String cid = cids.get(i);
            String title = i < titles.size() ? titles.get(i) : "下单群";
            try {
                OrderImportService.PeriodGeneration gen = orderImportService.generateForCollectedPeriod(cid);
                OrderImportService.GeneratedFiles files = gen.files();
                if (files.batch().getLines().isEmpty()) {
                    detail.append(title).append("当前时段和上个时段都没有已记录的订单；");
                    continue;
                }
                String gap = OrderImportService.exportGapHint(files.batch(), OrderImportService.ExportKind.ERP);
                if (!files.hasBoutique() && !files.hasCold()) {
                    detail.append(title).append(StringUtils.hasText(gap) ? gap : "没有可导入的订单").append('；');
                    continue;
                }
                if (erpFileStore != null) {
                    erpFileStore.save(cid,
                            files.hasBoutique() ? files.boutiqueErp() : null,
                            files.hasCold() ? files.coldErp() : null);
                }
                String which = gen.fromCurrent() ? "当前时段" : "上个时段";
                Path dir = Files.createTempDirectory("erp-assist-");
                if (files.hasBoutique()) {
                    Path f = dir.resolve("ERP-精品门店订单导入表格.xls");
                    Files.write(f, files.boutiqueErp());
                    var r = client.sendRobotPrivateFile(staffId, f, title + "-ERP-精品.xls");
                    if (r.success()) {
                        sent++;
                    } else {
                        detail.append(title).append("精品失败；");
                    }
                }
                if (files.hasCold()) {
                    Path f = dir.resolve("ERP-冷鲜顺丰导入表格.xls");
                    Files.write(f, files.coldErp());
                    var r = client.sendRobotPrivateFile(staffId, f, title + "-ERP-冷鲜.xls");
                    if (r.success()) {
                        sent++;
                    } else {
                        detail.append(title).append("冷鲜失败；");
                    }
                }
                detail.append(title).append("（").append(which).append("）");
                if (StringUtils.hasText(gap)) {
                    detail.append("\n").append(gap);
                }
                detail.append('；');
            } catch (Exception ex) {
                detail.append(title).append('=').append(ex.getMessage()).append(';');
            }
        }
        if (sent == 0) {
            return RobotReply.text("没有可下载的 ERP 导入表。"
                    + (detail.isEmpty() ? "当前时段和上个时段都没有已记录的订单。" : detail.toString()));
        }
        return RobotReply.text("已发送 " + sent + " 个导入文件到本单聊。"
                + (detail.isEmpty() ? "" : "\n" + detail));
    }

    private static List<String> stringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return out;
        }
        for (Object item : list) {
            if (item != null && StringUtils.hasText(String.valueOf(item))) {
                out.add(String.valueOf(item));
            }
        }
        return out;
    }

    private RobotReply traceWithReply(String staffId, String text, boolean wantReply) {
        List<OrderLogisticsUtteranceParser.Parsed> parsedList = OrderLogisticsUtteranceParser.parseAll(text);
        if (parsedList.isEmpty()) {
            Matcher m = MOBILE.matcher(text == null ? "" : text);
            if (!m.find()) {
                return RobotReply.text("请粘贴跟单话术（含订单号 SO…）或带上手机号，例如：查物流 13800138000");
            }
            parsedList = List.of(new OrderLogisticsUtteranceParser.Parsed(
                    "", "", "", m.group(), "", "", "", "", text, text));
        }
        StringBuilder all = new StringBuilder();
        int ok = 0;
        for (OrderLogisticsUtteranceParser.Parsed parsed : parsedList) {
            try {
                all.append(handleOneLogistics(staffId, parsed, wantReply)).append("\n\n---\n\n");
                ok++;
            } catch (Exception ex) {
                logLogistics(staffId, parsed.mobile(), parsed.raw(), "", "", "", false, ex.getMessage());
                all.append("### 订单 ").append(nullToEmpty(parsed.orderNo())).append("\n")
                        .append("查物流失败：")
                        .append(ex.getMessage() == null ? "请稍后重试" : ex.getMessage())
                        .append("\n\n---\n\n");
            }
        }
        if (ok == 0 && all.isEmpty()) {
            return RobotReply.text("未能识别有效订单号或手机号。");
        }
        return RobotReply.text(all.toString().trim());
    }

    private String handleOneLogistics(String staffId, OrderLogisticsUtteranceParser.Parsed parsed,
                                      boolean wantReply) {
        OrderTraceReplyAiAssist.Scene scene = null;
        if (wantReply) {
            var classified = traceReplyAiAssist.classify(parsed.raw());
            scene = classified.orElse(null);
        }
        // 话术里已经有订单号时只查这一单，不把同一手机号的其他订单带回来
        String lookupMobile = StringUtils.hasText(parsed.orderNo()) ? "" : parsed.mobile();
        TraceLookup looked = queryErpOrder(parsed.orderNo(), lookupMobile);
        OnlineKfDebaoTraceVO vo = looked.trace();
        if (!StringUtils.hasText(parsed.orderNo())
                && vo.getOrders() != null && vo.getOrders().size() > 1) {
            return "这个手机号对应多笔订单。请带上订单号（SO…）再查，避免把不相关的订单一起返回。";
        }
        OnlineKfDebaoTraceVO.OrderTrace hit = pickMatchedOrder(vo, parsed.orderNo());
        if (hit == null) {
            String info = orderInfoText(vo, parsed);
            String error = vo == null ? "" : vo.getError();
            logLogistics(staffId, parsed.mobile(), "", "", scene == null ? "" : scene.intent(), info,
                    false, error);
            return info;
        }
        String orderFacts = orderFacts(hit, parsed);
        String traceFacts = formatRoutes(hit);
        String script = wantReply ? customerScript(scene, hit, parsed) : "";
        String intent = scene == null ? "" : scene.intent();
        logLogistics(staffId, parsed.mobile(), orderFacts, traceFacts, intent, script,
                !StringUtils.hasText(vo == null ? null : vo.getError()),
                vo == null ? "" : nullToEmpty(vo.getError()));
        if (!wantReply) {
            return "### 订单基本信息\n" + orderFacts
                    + "\n\n### 物流轨迹\n" + (StringUtils.hasText(traceFacts) ? traceFacts : "暂无物流轨迹");
        }
        String traceBlock = "### 物流轨迹\n" + (StringUtils.hasText(traceFacts) ? traceFacts : "暂无物流轨迹");
        return "### 订单基本信息\n" + orderFacts
                + "\n\n### 给客户的标准回复\n" + script
                + "\n\n" + traceBlock;
    }

    /**
     * 导单配置页按订单号查单。查询和展示与 ERP 订单助手的订单基本信息、物流轨迹相同，不生成客户话术，也不记跟单日志。
     */
    public RobotOrderDebaoLookupVO lookupForConfig(String orderNo) {
        String no = orderNo == null ? "" : orderNo.trim();
        RobotOrderDebaoLookupVO out = new RobotOrderDebaoLookupVO();
        out.setOrderNo(no);
        var parsed = new OrderLogisticsUtteranceParser.Parsed(no, "", "", "", "", "", "", "", "", no);
        TraceLookup looked = queryErpOrder(no, "");
        OnlineKfDebaoTraceVO vo = looked.trace();
        out.setFilterSummary(looked.summary());
        out.setElapsedMs(vo == null ? 0 : vo.getElapsedMs());
        out.setError(vo == null ? null : vo.getError());
        out.setFound(pickMatchedOrder(vo, no) != null);
        out.setReply(orderInfoText(vo, parsed));
        return out;
    }

    /**
     * 有订单号时与导单配置相同：状态确认后按创建时间逐日读完再对单号，最多一个季度。没有订单号时按手机号查。
     */
    private TraceLookup queryErpOrder(String orderNo, String mobile) {
        var stored = debaoAppService.requireStored();
        if (StringUtils.hasText(orderNo)) {
            DebaoPopClient.WebOrderNoAttempt filtered = debaoPopClient.tryWebOrderNo(stored, orderNo);
            return new TraceLookup(filtered.trace(), filtered.summary());
        }
        return new TraceLookup(debaoPopClient.traceByKeys(stored, mobile, "", ""), "");
    }

    private record TraceLookup(OnlineKfDebaoTraceVO trace, String summary) {
    }

    /** 助手和导单配置共用的订单信息正文。列表没有正文时说明淘系订单不支持小工具查询；接口失败时返回「ERP查询失败」。 */
    String orderInfoText(OnlineKfDebaoTraceVO vo, OrderLogisticsUtteranceParser.Parsed parsed) {
        String orderNo = parsed == null ? "" : parsed.orderNo();
        OnlineKfDebaoTraceVO.OrderTrace hit = pickMatchedOrder(vo, orderNo);
        if (hit == null) {
            String error = vo == null ? "" : vo.getError();
            if (DebaoPopClient.ORDER_BEYOND_QUARTER.equals(error)) {
                return error;
            }
            return isErpCallFailure(error) ? "ERP查询失败：" + error : "ERP查无此订单";
        }
        String orderFacts = orderFacts(hit, parsed);
        String traceFacts = formatRoutes(hit);
        return "### 订单基本信息\n" + orderFacts
                + "\n\n### 物流轨迹\n" + (StringUtils.hasText(traceFacts) ? traceFacts : "暂无物流轨迹");
    }

    /**
     * 下单群近 90 天收集到了购买人、会员、营业员时，基本信息用收集结果。
     * 两个机器人都没收集到时，改展示企得宝接口已经返回的订单信息，不把这笔单说成超出一个季度。
     */
    private String orderFacts(OnlineKfDebaoTraceVO.OrderTrace hit, OrderLogisticsUtteranceParser.Parsed parsed) {
        String collected = collectedBasic(hit, parsed);
        if (StringUtils.hasText(collected)) {
            return collected;
        }
        String erp = erpFacts(hit, parsed);
        return StringUtils.hasText(erp) ? erp : "ERP已查到该订单，接口没有返回可展示的基本信息";
    }

    /**
     * 订单号只用来确认企得宝里有这笔单。收集到的基本信息按下单群近 90 天、收件人手机号取营业员、购买人、会员。
     * 购买人是发件人。会员只取积分到。发件人和收件人是同一人时另标自买。没有营业员就留空。
     * 没有收集记录时返回空，由调用方改展示企得宝字段。同一收货人手机号有多笔收录时，每笔都展示。
     */
    private String collectedBasic(OnlineKfDebaoTraceVO.OrderTrace hit, OrderLogisticsUtteranceParser.Parsed parsed) {
        String mobile = digits(firstNonBlank(
                hit == null ? "" : hit.getReceiverMobile(),
                parsed == null ? "" : parsed.mobile()));
        if (mobile.length() < 11) {
            return "";
        }
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList("""
                    SELECT source_msg_id, sender_name, sender_mobile, receiver_name, receiver_mobile,
                           salesperson, product_name, normalized_text, create_time
                      FROM robot_order_line
                     WHERE is_active = 1
                       AND create_time >= ?
                       AND receiver_mobile LIKE ?
                     ORDER BY id DESC
                     LIMIT 200
                    """, java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusDays(90)),
                    "%" + mobile + "%");
        } catch (Exception ex) {
            log.warn("load collected orders failed mobile={}: {}", mobile, ex.getMessage());
            return "";
        }
        return String.join("\n\n", collectedBlocks(rows, mobile, textParser));
    }

    /** 企得宝订单头里有值的项才写出来。会员、积分到仍只来自下单群收集，这里不拿下单人顶替。 */
    static String erpFacts(OnlineKfDebaoTraceVO.OrderTrace hit, OrderLogisticsUtteranceParser.Parsed parsed) {
        if (hit == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        line(sb, pair("订单号", firstNonBlank(hit.getOrderNo(), parsed == null ? "" : parsed.orderNo())));
        line(sb, pair("店铺", firstNonBlank(hit.getShopName(), parsed == null ? "" : parsed.shopOrChannel())));
        line(sb, pair("下单时间", hit.getOrderTime()));
        line(sb, pair("状态", orderStatusText(hit.getOrderStatus())));
        line(sb, pair("收件人", joinNamePhone(
                firstNonBlank(hit.getReceiverName(), parsed == null ? "" : parsed.receiverName()),
                firstNonBlank(hit.getReceiverMobile(), parsed == null ? "" : parsed.mobile()))));
        String address = joinNamePhone(hit.getReceiverRegion(), hit.getReceiverAddress());
        line(sb, pair("地址", address));
        line(sb, pair("商品", hit.getGoodsSummary()));
        line(sb, pair("发货人", hit.getSenderName()));
        line(sb, pair("下单人", joinNamePhone(hit.getBuyerName(), hit.getBuyerContact())));
        line(sb, pair("营业员", hit.getSalesperson()));
        line(sb, pair("卖家备注", hit.getSellerMessage()));
        line(sb, pair("买家留言", hit.getBuyerMessage()));
        line(sb, pair("系统备注", hit.getSystemRemark()));
        return sb.toString().trim();
    }

    private static String orderStatusText(String code) {
        String value = code == null ? "" : code.trim();
        return switch (value) {
            case "0" -> "未审核";
            case "1" -> "已审核";
            case "2" -> "待财审";
            case "9" -> "作废";
            default -> value;
        };
    }

    /**
     * 同一手机号命中的每一笔收录都留下。同一次收录里的多行只解析一遍。
     * 不同时间、不同购买人、会员、营业员或商品的收录各自成段。
     */
    static List<String> collectedBlocks(List<Map<String, Object>> rows, String receiverMobile, OrderTextParser parser) {
        java.util.LinkedHashSet<String> seenPaste = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> blocks = new java.util.LinkedHashSet<>();
        if (rows == null) {
            return List.of();
        }
        for (Map<String, Object> row : rows) {
            if (row == null) {
                continue;
            }
            String text = str(row.get("normalized_text"));
            if (StringUtils.hasText(text) && !seenPaste.add(text + "\n@" + str(row.get("create_time")))) {
                continue;
            }
            for (String block : blocksOf(row, receiverMobile, parser)) {
                if (StringUtils.hasText(block)) {
                    blocks.add(block);
                }
            }
        }
        return new ArrayList<>(blocks);
    }

    private static List<String> blocksOf(Map<String, Object> row, String receiverMobile, OrderTextParser parser) {
        String text = str(row.get("normalized_text"));
        OrderBatch batch = StringUtils.hasText(text) && parser != null ? parser.parse(text) : new OrderBatch();
        List<OrderLine> hits = new ArrayList<>();
        if (batch.getLines() != null) {
            for (OrderLine line : batch.getLines()) {
                if (line != null && digits(line.getReceiverMobile()).contains(receiverMobile)) {
                    hits.add(line);
                }
            }
        }
        if (hits.isEmpty()) {
            String block = identityOf(row, null, batch, text);
            return StringUtils.hasText(block) ? List.of(block) : List.of();
        }
        java.util.LinkedHashSet<String> blocks = new java.util.LinkedHashSet<>();
        for (OrderLine line : hits) {
            String block = identityOf(row, line, batch, text);
            if (StringUtils.hasText(block)) {
                blocks.add(block);
            }
        }
        return new ArrayList<>(blocks);
    }

    private static String identityOf(Map<String, Object> row, OrderLine matched, OrderBatch batch, String text) {
        String senderName = firstNonBlank(matched == null ? "" : matched.getSenderName(), str(row.get("sender_name")));
        String senderMobile = firstNonBlank(matched == null ? "" : matched.getSenderMobile(), str(row.get("sender_mobile")));
        String recvName = firstNonBlank(matched == null ? "" : matched.getReceiverName(), str(row.get("receiver_name")));
        String recvMobile = firstNonBlank(matched == null ? "" : matched.getReceiverMobile(), str(row.get("receiver_mobile")));
        String salesperson = firstNonBlank(batch == null ? "" : batch.getSalesperson(), str(row.get("salesperson")));
        boolean wrotePoints = text.contains("积分到");
        String member = wrotePoints && batch != null ? joinNamePhone(batch.getMemberName(), batch.getMemberMobile()) : "";
        boolean self = sameParty(senderName, senderMobile, recvName, recvMobile);
        String buyer = joinNamePhone(senderName, senderMobile);
        String product = firstNonBlank(matched == null ? "" : matched.getProductName(), str(row.get("product_name")));
        Object at = row.get("create_time");
        return formatCollectedIdentity(at == null ? "" : String.valueOf(at), buyer, member, salesperson, self, product);
    }

    /** 会员只展示积分到。自买单独成行，不写进会员。商品用来区分同一手机号的多笔收录。 */
    static String formatCollectedIdentity(String when, String buyer, String member, String salesperson, boolean selfBuy) {
        return formatCollectedIdentity(when, buyer, member, salesperson, selfBuy, "");
    }

    static String formatCollectedIdentity(String when, String buyer, String member, String salesperson,
                                          boolean selfBuy, String product) {
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(when)) {
            sb.append(when.trim());
        }
        line(sb, pair("购买人", buyer));
        line(sb, pair("会员", member));
        line(sb, pair("营业员", salesperson));
        line(sb, pair("商品", product));
        if (selfBuy) {
            line(sb, "自买");
        }
        return sb.toString().trim();
    }

    static boolean sameParty(String nameA, String mobileA, String nameB, String mobileB) {
        String da = digits(mobileA);
        String db = digits(mobileB);
        if (da.length() >= 11 && da.equals(db)) {
            return true;
        }
        String na = nameA == null ? "" : nameA.replaceAll("\\d", "").trim();
        String nb = nameB == null ? "" : nameB.replaceAll("\\d", "").trim();
        return na.length() >= 2 && na.equals(nb);
    }

    private static String digits(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            }
        }
        if (sb.length() > 11) {
            return sb.substring(sb.length() - 11);
        }
        return sb.toString();
    }

    private String customerScript(OrderTraceReplyAiAssist.Scene scene,
                                  OnlineKfDebaoTraceVO.OrderTrace hit,
                                  OrderLogisticsUtteranceParser.Parsed parsed) {
        if (!traceReplyAiAssist.available()) {
            return "话术场景要先用 AI 分析您粘贴的第一段话，当前 AI 未启用。";
        }
        if (scene == null) {
            return "没能从您粘贴的第一段话里判断出场景，请再发一次跟单说明。";
        }
        if (OrderTraceReplyAiAssist.INTENT_UNKNOWN.equals(scene.intent())) {
            return "这段话没有对上四个标准场景（无人接听已放置、代签收、联系不上需协助、不清楚发件人拒收），请人工写回复。";
        }
        String receiver = firstNonBlank(hit == null ? "" : hit.getReceiverName(), parsed.receiverName());
        String goods = goodsNameOnly(hit == null ? "" : hit.getGoodsSummary());
        String place = firstNonBlank(scene.place(), parsed.placeHint());
        String buyer = firstNonBlank(scene.buyerName(), hit == null ? "" : hit.getSenderName());
        return OrderTraceReplyAiAssist.renderReply(scene.intent(), receiver, goods, place, scene.proxyWho(), buyer);
    }

    private static OnlineKfDebaoTraceVO.OrderTrace pickMatchedOrder(OnlineKfDebaoTraceVO vo, String orderNo) {
        if (vo == null || vo.getOrders() == null || vo.getOrders().isEmpty()) {
            return null;
        }
        if (!StringUtils.hasText(orderNo) || vo.getOrders().size() == 1) {
            return vo.getOrders().size() == 1 ? vo.getOrders().get(0) : null;
        }
        String want = orderNo.trim();
        for (OnlineKfDebaoTraceVO.OrderTrace ot : vo.getOrders()) {
            if (ot == null) {
                continue;
            }
            if (want.equals(nullToEmpty(ot.getOrderNo()).trim())) {
                return ot;
            }
        }
        return null;
    }

    private static String joinNamePhone(String name, String phone) {
        String n = name == null ? "" : name.trim();
        String p = phone == null ? "" : phone.trim();
        if (!StringUtils.hasText(n)) {
            return p;
        }
        if (!StringUtils.hasText(p) || n.contains(p)) {
            return n;
        }
        return n + " " + p;
    }

    private static String pair(String label, String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        String text = value.trim();
        return StringUtils.hasText(label) ? label + " " + text : text;
    }

    private static void line(StringBuilder sb, String... parts) {
        StringBuilder row = new StringBuilder();
        if (parts != null) {
            for (String part : parts) {
                if (!StringUtils.hasText(part)) {
                    continue;
                }
                if (!row.isEmpty()) {
                    row.append(" · ");
                }
                row.append(part.trim());
            }
        }
        if (row.isEmpty()) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append('\n');
        }
        sb.append(row);
    }

    /** 网关、凭证、超时才算调用失败；查无订单不要带上这段。 */
    private static boolean isErpCallFailure(String error) {
        if (!StringUtils.hasText(error)) {
            return false;
        }
        return error.contains("失败") || error.contains("拒绝") || error.contains("凭证")
                || error.contains("无法连接") || error.contains("时间");
    }

    private static String formatRoutes(OnlineKfDebaoTraceVO.OrderTrace hit) {
        if (hit == null || hit.getTraces() == null || hit.getTraces().isEmpty()) {
            if (hit != null && StringUtils.hasText(hit.getError())) {
                return hit.getError();
            }
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(hit.getLogisticsNo())) {
            sb.append("运单：").append(hit.getLogisticsNo()).append('\n');
        }
        int n = 0;
        for (OnlineKfDebaoTraceVO.RouteNode r : hit.getTraces()) {
            if (n++ >= 8) {
                break;
            }
            sb.append("- ").append(nullToEmpty(r.getAcceptTime())).append(' ')
                    .append(StringUtils.hasText(r.getRemark()) ? r.getRemark() : nullToEmpty(r.getAcceptAddress()))
                    .append('\n');
        }
        return sb.toString().trim();
    }

    private static String goodsNameOnly(String summary) {
        if (!StringUtils.hasText(summary)) {
            return "";
        }
        String first = summary.split("；")[0].trim();
        return first.replaceFirst("\\s+\\d+(?:\\.\\d+)?件$", "").trim();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return "";
    }

    private void logLogistics(String staffId, String mobile, String orderJson, String traceJson,
                              String intent, String reply, boolean ok, String err) {
        try {
            jdbc.update("""
                    INSERT INTO robot_logistics_query_log
                      (staff_id, query_mobile, order_snapshot_json, trace_json, ai_intent,
                       reply_text, success, error_msg, is_active)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1)
                    """, nullToEmpty(staffId), nullToEmpty(mobile), orderJson, traceJson,
                    nullToEmpty(intent), reply, ok ? 1 : 0, nullToEmpty(err));
        } catch (Exception ex) {
            log.debug("logistics log skipped: {}", ex.getMessage());
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
