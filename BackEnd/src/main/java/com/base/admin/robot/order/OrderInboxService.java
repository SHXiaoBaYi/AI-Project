package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导单汇总窗口与本地兜底收录。
 * <p>时段出表窗口：当前时刻的「上一段 A/B」（与 {@link OrderShipPeriod#previous} 一致）。
 * 改单预览仍可用 last_success→现在 的遗留窗口；inbox / 群消息库为主数据源。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderInboxService {

    private final JdbcTemplate jdbc;
    private final OrderTextParser textParser;
    private final OrderGroupChatPullService groupChatPullService;
    private final OrderGroupMessageStore groupMessageStore;
    private final OrderCorrectionAiAssist correctionAiAssist;
    private final OrderImportConfigService orderImportConfigService;

    /** 群文件不走 @ 回调，时段窗口从群文件空间补读。单测可不注入。 */
    @Autowired(required = false)
    private OrderGroupFilePullService groupFilePullService;

    /** 文件/表格已解析出的订单块：不再二次用话术规则过滤。 */
    public void collectParsed(String openConversationId, String staffId, String content) {
        collectParsed(openConversationId, staffId, content, "");
    }

    public void collectParsed(String openConversationId, String staffId, String content, String msgId) {
        collectRaw(openConversationId, staffId, content, msgId);
    }

    public void collect(String openConversationId, String staffId, String content) {
        collect(openConversationId, staffId, content, null);
    }

    public void collect(String openConversationId, String staffId, String content, java.time.LocalDateTime collectedAt) {
        collect(openConversationId, staffId, content, collectedAt, "");
    }

    public void collect(String openConversationId, String staffId, String content, java.time.LocalDateTime collectedAt,
                        String msgId) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(content)) {
            return;
        }
        boolean orderLike = textParser.looksLikeOrderText(content)
                || (content.contains("收件人") && content.contains("地址"))
                || OrderWindowMerger.isCorrectionMessage(content)
                || OrderWindowMerger.looksLikeCorrection(content)
                || addonBody(content);
        if (!orderLike) {
            return;
        }
        String body = content.trim();
        if (body.length() > 20000) {
            body = body.substring(0, 20000);
        }
        String mid = msgId == null ? "" : msgId.trim();
        if (mid.length() > 128) {
            mid = mid.substring(0, 128);
        }
        if (collectedAt == null) {
            jdbc.update("""
                    INSERT INTO robot_order_inbox
                      (open_conversation_id, staff_id, msg_id, content, consumed, create_time, is_active)
                    VALUES (?, ?, ?, ?, 0, NOW(), 1)
                    """, openConversationId.trim(),
                    staffId == null ? "" : staffId.trim(),
                    mid,
                    body);
        } else {
            jdbc.update("""
                    INSERT INTO robot_order_inbox
                      (open_conversation_id, staff_id, msg_id, content, consumed, create_time, is_active)
                    VALUES (?, ?, ?, ?, 0, ?, 1)
                    """, openConversationId.trim(),
                    staffId == null ? "" : staffId.trim(),
                    mid,
                    body,
                    Timestamp.valueOf(collectedAt));
        }
    }

    /** 把同一段原文的收件箱时间改到指定收录时间，下载 ERP 的时段和顺序都按这个时间。 */
    public void stampContentTime(String openConversationId, String content, LocalDateTime collectedAt) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(content) || collectedAt == null) {
            return;
        }
        jdbc.update("""
                UPDATE robot_order_inbox
                   SET create_time = ?
                 WHERE open_conversation_id = ? AND is_active = 1 AND content = ?
                """, Timestamp.valueOf(collectedAt), openConversationId.trim(), content.trim());
    }

    /**
     * 先让 AI 判断是否在修改已记录订单。确认是修改时保存修改指令并返回改动说明。
     * 不是修改时返回 null，交给原来的收录流程。
     */
    public String tryCorrect(String openConversationId, String staffId, String text) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(text)) {
            return null;
        }
        boolean completeOrder = textParser.looksLikeOrderText(text)
                && !OrderWindowMerger.isCorrectionMessage(text)
                && !OrderWindowMerger.looksLikeCorrection(text);
        if (completeOrder && (correctionAiAssist == null || !correctionAiAssist.available())) {
            return null;
        }
        List<String> before = windowBefore(openConversationId, text);
        List<OrderLine> recorded = OrderWindowMerger.snapshot(before, body -> textParser.parse(body));
        if (correctionAiAssist != null && correctionAiAssist.available()) {
            var analyzed = correctionAiAssist.analyze(text, recorded);
            if (analyzed.isPresent() && analyzed.get().correct()) {
                List<String> ids = OrderWindowMerger.latestOrderIds(before, body -> textParser.parse(body));
                List<OrderLine> targets = OrderWindowMerger.selectTargets(recorded, analyzed.get(), ids);
                if (targets.isEmpty()) {
                    return "没有找到要修改的已记录订单，请说明收件人或引用原订单消息后再改。";
                }
                String instruction = correctionAiAssist.toInstruction(analyzed.get(), targets);
                List<OrderLine> copy = OrderWindowMerger.snapshot(before, body -> textParser.parse(body));
                OrderWindowMerger.CorrectionReply applied = OrderWindowMerger.applyInstruction(
                        copy, instruction.substring(OrderCorrectionAiAssist.MARK.length()), ids);
                collectRaw(openConversationId, staffId, instruction, "");
                return applied.message();
            }
            if (analyzed.isPresent() && !"correct".equals(analyzed.get().intent())
                    && !OrderWindowMerger.isCorrectionMessage(text)) {
                return null;
            }
        }
        if (OrderWindowMerger.isCorrectionMessage(text) || OrderWindowMerger.looksLikeCorrection(text)) {
            return correctionReply(openConversationId, text);
        }
        return null;
    }

    private List<String> windowBefore(String openConversationId, String text) {
        List<String> before = new ArrayList<>();
        try {
            LocalDateTime start = windowStart(openConversationId);
            if (groupMessageStore != null) {
                for (String stored : groupMessageStore.listWindowContents(openConversationId, start)) {
                    addWindowText(before, stored, true);
                }
            }
        } catch (Exception ex) {
            log.warn("load stored messages for correction failed: {}", ex.getMessage());
        }
        String key = text.trim().replaceAll("\\s+", "");
        before.removeIf(item -> item != null && key.equals(item.replaceAll("\\s+", "")));
        return before;
    }

    private void collectRaw(String openConversationId, String staffId, String content, String msgId) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(content)) {
            return;
        }
        String body = content.trim();
        if (body.length() > 20000) {
            body = body.substring(0, 20000);
        }
        String mid = msgId == null ? "" : msgId.trim();
        if (mid.length() > 128) {
            mid = mid.substring(0, 128);
        }
        jdbc.update("""
                INSERT INTO robot_order_inbox
                  (open_conversation_id, staff_id, msg_id, content, consumed, create_time, is_active)
                VALUES (?, ?, ?, ?, 0, NOW(), 1)
                """, openConversationId.trim(),
                staffId == null ? "" : staffId.trim(),
                mid,
                body);
    }

    /** 修改已记录订单后，返回改了哪一项以及改成的内容。 */
    public String correctionReply(String openConversationId, String text) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(text)) {
            return "没有找到要修改的已记录订单，请说明收件人或引用原订单消息后再改。";
        }
        List<String> before = new ArrayList<>();
        try {
            LocalDateTime start = windowStart(openConversationId);
            if (groupMessageStore != null) {
                for (String stored : groupMessageStore.listWindowContents(openConversationId, start)) {
                    addWindowText(before, stored, true);
                }
            }
        } catch (Exception ex) {
            log.warn("load stored messages for correction failed: {}", ex.getMessage());
        }
        String key = text.trim().replaceAll("\\s+", "");
        before.removeIf(item -> item != null && key.equals(item.replaceAll("\\s+", "")));
        OrderWindowMerger.CorrectionReply reply = OrderWindowMerger.previewCorrection(
                before, text, body -> textParser.parse(body));
        return reply.message();
    }

    /**
     * 汇总窗口起点：上次导单成功时间；若无则机器人进群时间；再无则近 7 天。
     */
    public LocalDateTime windowStart(String openConversationId) {
        try {
            Timestamp ts = jdbc.query("""
                    SELECT last_success_at FROM robot_order_group_state
                     WHERE open_conversation_id = ? AND is_active = 1
                    """, rs -> rs.next() ? rs.getTimestamp(1) : null, openConversationId);
            if (ts != null) {
                return ts.toLocalDateTime();
            }
        } catch (Exception ex) {
            log.debug("load last_success_at failed: {}", ex.getMessage());
        }
        try {
            Timestamp joined = jdbc.query("""
                    SELECT COALESCE(joined_at, create_time) FROM robot_group_profile
                     WHERE open_conversation_id = ? AND is_active = 1
                    """, rs -> rs.next() ? rs.getTimestamp(1) : null, openConversationId);
            if (joined != null) {
                return joined.toLocalDateTime();
            }
        } catch (Exception ex) {
            log.debug("load group joined_at failed: {}", ex.getMessage());
        }
        return LocalDateTime.now().minusDays(7);
    }

    public record WindowLoad(List<String> texts, LocalDateTime windowStart, String pullNote, boolean pullOk) {
    }

    public record PeriodLoad(List<String> texts, OrderShipPeriod.Range range, String fileNote,
                             List<LocalDateTime> collectedAt) {
        public PeriodLoad(List<String> texts, OrderShipPeriod.Range range, String fileNote) {
            this(texts, range, fileNote, List.of());
        }

        public PeriodLoad(List<String> texts, OrderShipPeriod.Range range) {
            this(texts, range, "");
        }
    }

    /** 当前时刻所在时段内已记录的订单。不在任何时段内时 range 为 null、正文为空。 */
    public PeriodLoad loadCurrentPeriodTexts(String conversationId) {
        OrderShipPeriod.Range range = OrderShipPeriod.current(LocalDateTime.now(), listPeriods(conversationId));
        if (range == null) {
            return new PeriodLoad(List.of(), null);
        }
        return loadRange(conversationId, range);
    }

    /**
     * 取当前时刻上一个配置时间段（上一段 A/B）内已记录的订单。
     * 发货单单聊与下单群时段导出共用。
     */
    public PeriodLoad loadPreviousPeriodTexts(String conversationId) {
        OrderShipPeriod.Range range = previousPeriodRange(conversationId);
        return loadRange(conversationId, range);
    }

    /** 只算上一段起止，不读群文件、不拉订单正文。 */
    public OrderShipPeriod.Range previousPeriodRange(String conversationId) {
        return OrderShipPeriod.previous(LocalDateTime.now(), listPeriods(conversationId));
    }

    /** 加单完毕要核对的时段：结束后 1 小时内对上一段，其后对当前段。 */
    public OrderShipPeriod.Range addonCommandPeriod(String conversationId, LocalDateTime now) {
        return OrderAddonIntent.targetPeriod(now, listPeriods(conversationId));
    }

    /** 这一段里还没出过表的加单。普通时段导出不会读这些正文。 */
    public PeriodLoad loadPendingAddon(String conversationId, OrderShipPeriod.Range period) {
        if (!StringUtils.hasText(conversationId) || period == null) {
            return new PeriodLoad(List.of(), period);
        }
        OrderShipPeriod.Range window = addonWindow(conversationId, period);
        java.util.Set<String> consumed = consumedAddonKeys(conversationId, window);
        List<String> chron = new ArrayList<>();
        List<LocalDateTime> times = new ArrayList<>();
        Timestamp startTs = Timestamp.valueOf(window.start());
        Timestamp endTs = Timestamp.valueOf(window.endExclusive());
        try {
            if (groupMessageStore != null) {
                for (OrderGroupMessageStore.TimedContent stored : groupMessageStore.listRangeTimed(
                        conversationId, window.start(), window.endExclusive())) {
                    addAddonText(chron, times, stored.content(), stored.collectedAt(), consumed);
                }
            }
        } catch (Exception ex) {
            log.warn("load addon group messages failed: {}", ex.getMessage());
        }
        try {
            for (SourcedText row : queryInbox(conversationId, startTs, endTs)) {
                addAddonText(chron, times, row.content(), row.collectedAt(), consumed);
            }
        } catch (Exception ex) {
            log.warn("load addon inbox failed: {}", ex.getMessage());
        }
        try {
            for (SourcedText row : queryMessageLog(conversationId, startTs, endTs)) {
                addAddonText(chron, times, row.content(), row.collectedAt(), consumed);
            }
        } catch (Exception ex) {
            log.warn("load addon message log failed: {}", ex.getMessage());
        }
        return new PeriodLoad(chron, period, "", times);
    }

    /**
     * 这一段上一次加单完毕成功的时刻。sliceKey 对不上（换了日期或 AJD/BJD）时当作还没出过。
     */
    public LocalDateTime addonClosedAt(String conversationId, String sliceKey) {
        if (!StringUtils.hasText(conversationId) || !StringUtils.hasText(sliceKey)) {
            return null;
        }
        try {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT addon_closed_key, addon_closed_at
                      FROM robot_order_group_state
                     WHERE open_conversation_id = ? AND is_active = 1
                    """, conversationId.trim());
            if (rows.isEmpty() || rows.get(0).get("addon_closed_at") == null) {
                return null;
            }
            if (!sliceKey.equals(String.valueOf(rows.get(0).get("addon_closed_key")))) {
                return null;
            }
            Object at = rows.get(0).get("addon_closed_at");
            if (at instanceof Timestamp ts) {
                return ts.toLocalDateTime();
            }
            if (at instanceof LocalDateTime time) {
                return time;
            }
            return null;
        } catch (Exception ex) {
            log.warn("load addon close time failed: {}", ex.getMessage());
            return null;
        }
    }

    /** 加单文件发出去之后记下这次的时刻，下一次只出这之后的加单。 */
    public void markAddonClosed(String conversationId, String sliceKey, LocalDateTime closedAt) {
        if (!StringUtils.hasText(conversationId) || !StringUtils.hasText(sliceKey) || closedAt == null) {
            return;
        }
        jdbc.update("""
                INSERT INTO robot_order_group_state
                  (open_conversation_id, last_success_msg, addon_closed_key, addon_closed_at, is_active)
                VALUES (?, '', ?, ?, 1)
                ON DUPLICATE KEY UPDATE
                  addon_closed_key = VALUES(addon_closed_key),
                  addon_closed_at = VALUES(addon_closed_at),
                  is_active = 1
                """, conversationId.trim(), sliceKey.trim(), Timestamp.valueOf(closedAt));
    }

    /**
     * 加单资料已经发出去之后，才把这一刀里的加单标成已消费。
     * afterExclusive 为空时从本段窗口起点算；untilInclusive 是这次加单完毕的时刻。
     */
    public void markAddonConsumed(String conversationId, OrderShipPeriod.Range period,
                                  LocalDateTime afterExclusive, LocalDateTime untilInclusive) {
        if (!StringUtils.hasText(conversationId) || period == null) {
            return;
        }
        OrderShipPeriod.Range window = addonWindow(conversationId, period);
        LocalDateTime from = afterExclusive == null ? window.start().minusSeconds(1) : afterExclusive;
        LocalDateTime to = untilInclusive == null ? window.endExclusive().minusSeconds(1) : untilInclusive;
        jdbc.update("""
                UPDATE robot_order_inbox SET consumed = 1
                 WHERE open_conversation_id = ? AND consumed = 0 AND is_active = 1
                   AND content LIKE '%加单%'
                   AND create_time > ? AND create_time <= ?
                """, conversationId.trim(), Timestamp.valueOf(from), Timestamp.valueOf(to));
    }

    /** 加单交易编号用的那一段：紧接在所核对时段后面、正在写加单的这一段。 */
    public OrderShipPeriod.Range addonTradeRange(String conversationId, OrderShipPeriod.Range period) {
        return OrderAddonIntent.tradeRange(period, listPeriods(conversationId));
    }

    private OrderShipPeriod.Range addonWindow(String conversationId, OrderShipPeriod.Range period) {
        return OrderAddonIntent.window(period, listPeriods(conversationId));
    }

    private java.util.Set<String> consumedAddonKeys(String conversationId, OrderShipPeriod.Range window) {
        java.util.Set<String> keys = new java.util.HashSet<>();
        try {
            List<String> rows = jdbc.query("""
                    SELECT content FROM robot_order_inbox
                     WHERE open_conversation_id = ? AND is_active = 1 AND consumed = 1
                       AND content LIKE '%加单%'
                       AND create_time >= ? AND create_time < ?
                    """, (rs, i) -> rs.getString(1), conversationId,
                    Timestamp.valueOf(window.start()), Timestamp.valueOf(window.endExclusive()));
            for (String content : rows) {
                if (StringUtils.hasText(content)) {
                    keys.add(content.replaceAll("\\s+", ""));
                }
            }
        } catch (Exception ex) {
            log.warn("load consumed addon keys failed: {}", ex.getMessage());
        }
        return keys;
    }

    private void addAddonText(List<String> chron, List<LocalDateTime> times, String content, LocalDateTime collectedAt,
                              java.util.Set<String> consumed) {
        if (!addonBody(content)) {
            return;
        }
        String text = content.trim();
        String key = text.replaceAll("\\s+", "");
        if (consumed.contains(key)) {
            return;
        }
        for (int i = 0; i < chron.size(); i++) {
            String existing = chron.get(i);
            if (existing != null && key.equals(existing.replaceAll("\\s+", ""))) {
                if (collectedAt != null && i < times.size() && times.get(i) == null) {
                    times.set(i, collectedAt);
                }
                return;
            }
        }
        chron.add(text);
        times.add(collectedAt);
    }

    private boolean addonBody(String content) {
        if (!OrderAddonIntent.isAddonOrder(content)) {
            return false;
        }
        return textParser.looksLikeOrderText(content)
                || ((content.contains("收件人") || content.contains("收货人")) && content.contains("地址"));
    }

    private List<com.base.admin.domain.vo.RobotOrderTradePeriodVO> listPeriods(String conversationId) {
        if (orderImportConfigService == null) {
            return List.of();
        }
        Long ruleId = orderImportConfigService.matchRuleId(conversationId);
        if (ruleId == null) {
            return orderImportConfigService.listPeriods();
        }
        return orderImportConfigService.listPeriods(ruleId);
    }

    private PeriodLoad loadRange(String conversationId, OrderShipPeriod.Range range) {
        List<String> chron = new ArrayList<>();
        List<LocalDateTime> times = new ArrayList<>();
        if (!StringUtils.hasText(conversationId) || range == null) {
            return new PeriodLoad(chron, range);
        }
        AddonMarks addon = addonMarks(conversationId, range.start(), range.endExclusive());
        fillCollected(conversationId, range.start(), range.endExclusive(), chron, times, addon);
        return new PeriodLoad(chron, range, "", times);
    }

    /**
     * 业务日汇总：D 14:00（含）～ D+1 14:00（不含）= B 下午 + A 上午。
     */
    public DayLoad loadDayTexts(String conversationId, LocalDate businessDay) {
        OrderShipPeriod.Range range = OrderShipPeriod.businessDayRange(
                businessDay == null ? OrderShipPeriod.businessDayOf(LocalDateTime.now()) : businessDay);
        LocalDate d = range.start().toLocalDate();
        LocalDateTime start = range.start();
        LocalDateTime endExclusive = range.endExclusive();
        List<String> chron = new ArrayList<>();
        List<LocalDateTime> times = new ArrayList<>();
        if (!StringUtils.hasText(conversationId)) {
            return new DayLoad(chron, d, start, endExclusive);
        }
        AddonMarks addon = addonMarks(conversationId, start, endExclusive);
        fillCollected(conversationId, start, endExclusive, chron, times, addon);
        appendGroupSpaceFiles(chron, times, conversationId, start, addon);
        return new DayLoad(chron, d, start, endExclusive, times);
    }

    public record DayLoad(List<String> texts, LocalDate businessDay, LocalDateTime start, LocalDateTime endExclusive,
                          List<LocalDateTime> collectedAt) {
        public DayLoad(List<String> texts, LocalDate businessDay, LocalDateTime start, LocalDateTime endExclusive) {
            this(texts, businessDay, start, endExclusive, List.of());
        }
    }

    private void fillCollected(String conversationId, LocalDateTime start, LocalDateTime endExclusive,
                               List<String> chron, List<LocalDateTime> times, AddonMarks addon) {
        try {
            if (groupMessageStore != null) {
                for (OrderGroupMessageStore.TimedContent stored : groupMessageStore.listRangeTimed(
                        conversationId, start, endExclusive)) {
                    addWindowText(chron, times, stored.msgId(), stored.content(), stored.collectedAt(), true, addon);
                }
            }
        } catch (Exception ex) {
            log.warn("load period group messages failed: {}", ex.getMessage());
        }
        Timestamp startTs = Timestamp.valueOf(start);
        Timestamp endTs = Timestamp.valueOf(endExclusive);
        try {
            for (SourcedText row : queryInbox(conversationId, startTs, endTs)) {
                addWindowText(chron, times, row.msgId(), row.content(), row.collectedAt(), false, addon);
            }
        } catch (Exception ex) {
            log.warn("load period inbox failed: {}", ex.getMessage());
        }
        try {
            for (SourcedText row : queryMessageLog(conversationId, startTs, endTs)) {
                addWindowText(chron, times, row.msgId(), row.content(), row.collectedAt(), false, addon);
            }
        } catch (Exception ex) {
            log.warn("load period message log failed: {}", ex.getMessage());
        }
    }

    private record SourcedText(String msgId, String content, LocalDateTime collectedAt) {
    }

    private List<SourcedText> queryInbox(String conversationId, Timestamp start, Timestamp end) {
        return jdbc.query("""
                SELECT IFNULL(msg_id, ''), content, create_time FROM robot_order_inbox
                 WHERE open_conversation_id = ? AND is_active = 1
                   AND create_time >= ? AND create_time < ?
                 ORDER BY id ASC
                """, (rs, i) -> new SourcedText(rs.getString(1), rs.getString(2), toTime(rs.getTimestamp(3))),
                conversationId, start, end);
    }

    private List<SourcedText> queryMessageLog(String conversationId, Timestamp start, Timestamp end) {
        return jdbc.query("""
                SELECT IFNULL(msg_id, ''), content, create_time FROM robot_message_log
                 WHERE open_conversation_id = ? AND direction = 'IN' AND is_active = 1
                   AND create_time >= ? AND create_time < ?
                 ORDER BY id ASC
                """, (rs, i) -> new SourcedText(rs.getString(1), rs.getString(2), toTime(rs.getTimestamp(3))),
                conversationId, start, end);
    }

    private static LocalDateTime toTime(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }

    public void markPeriodConsumed(String conversationId, LocalDateTime start, LocalDateTime endExclusive) {
        if (!StringUtils.hasText(conversationId) || start == null || endExclusive == null) {
            return;
        }
        jdbc.update("""
                UPDATE robot_order_inbox SET consumed = 1
                 WHERE open_conversation_id = ? AND consumed = 0 AND is_active = 1
                   AND create_time >= ? AND create_time < ?
                   AND content NOT LIKE '%加单%'
                """, conversationId, Timestamp.valueOf(start), Timestamp.valueOf(endExclusive));
        jdbc.update("""
                INSERT INTO robot_order_group_state
                  (open_conversation_id, last_success_at, last_success_msg, is_active)
                VALUES (?, NOW(), ?, 1)
                ON DUPLICATE KEY UPDATE
                  last_success_at = NOW(),
                  last_success_msg = VALUES(last_success_msg),
                  is_active = 1
                """, conversationId, "private period");
    }

    /**
     * 汇总上次生成成功之后、到本次采集或生成之前的全部 @ 机器人订单消息。
     * 每日定时采集与手动「生成发货单」共用这一窗口。
     * 不同订单全部保留；修改消息留给汇总时覆盖原订单。
     */
    public WindowLoad loadWindowTexts(String openConversationId) {
        LocalDateTime start = windowStart(openConversationId);
        LocalDateTime end = LocalDateTime.now().plusDays(1);
        AddonMarks addon = addonMarks(openConversationId, start, end);
        List<String> chron = new ArrayList<>();
        String pullNote = "";
        boolean pullOk = false;
        try {
            if (groupMessageStore != null) {
                for (OrderGroupMessageStore.TimedContent stored : groupMessageStore.listRangeTimed(
                        openConversationId, start, end)) {
                    addWindowText(chron, null, stored.msgId(), stored.content(), stored.collectedAt(), true, addon);
                }
            }
        } catch (Exception ex) {
            log.warn("load stored @ messages failed: {}", ex.getMessage());
        }
        try {
            OrderGroupChatPullService.PullResult pull = groupChatPullService.pullOrderTexts(openConversationId, start);
            pullNote = pull.note() == null ? "" : pull.note();
            pullOk = pull.ok();
            if (pull.orderTexts() != null) {
                for (String text : pull.orderTexts()) {
                    addWindowText(chron, null, "", text, null, false, addon);
                }
            }
        } catch (Exception ex) {
            pullNote = "拉群消息异常：" + ex.getMessage();
            log.warn("pull order texts failed: {}", ex.getMessage());
        }

        Timestamp startTs = Timestamp.valueOf(start);
        Timestamp endTs = Timestamp.valueOf(end);
        try {
            List<SourcedText> inbox = jdbc.query("""
                    SELECT IFNULL(msg_id, ''), content, create_time FROM robot_order_inbox
                     WHERE open_conversation_id = ? AND is_active = 1 AND consumed = 0
                       AND create_time >= ? AND create_time < ?
                     ORDER BY id ASC
                    """, (rs, i) -> new SourcedText(rs.getString(1), rs.getString(2), toTime(rs.getTimestamp(3))),
                    openConversationId, startTs, endTs);
            for (SourcedText row : inbox) {
                addWindowText(chron, null, row.msgId(), row.content(), row.collectedAt(), false, addon);
            }
        } catch (Exception ex) {
            log.warn("load order inbox failed: {}", ex.getMessage());
        }
        try {
            for (SourcedText row : queryMessageLog(openConversationId, startTs, endTs)) {
                addWindowText(chron, null, row.msgId(), row.content(), row.collectedAt(), false, addon);
            }
        } catch (Exception ex) {
            log.warn("load order message log failed: {}", ex.getMessage());
        }
        return new WindowLoad(chron, start, pullNote, pullOk);
    }

    /**
     * 发货单文件无法和 @ 放在同一条消息里，机器人回调收不到。
     * 已建档的群在出表窗口从群文件空间补读，单聊会话跳过。
     */
    /** @return 读群文件失败时的说明；成功或没有群档案时为空 */
    private String appendGroupSpaceFiles(List<String> chron, List<LocalDateTime> times,
                                         String conversationId, LocalDateTime start, AddonMarks addon) {
        if (groupFilePullService == null || jdbc == null || !StringUtils.hasText(conversationId) || start == null) {
            return "";
        }
        try {
            Integer groups = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM robot_group_profile
                     WHERE open_conversation_id = ? AND is_active = 1
                    """, Integer.class, conversationId.trim());
            if (groups == null || groups == 0) {
                return "";
            }
            OrderGroupFilePullService.FilePull files = groupFilePullService.pullWindowFiles(conversationId.trim(), start);
            int added = 0;
            if (files.orderTexts() != null) {
                for (String text : files.orderTexts()) {
                    int before = chron.size();
                    addWindowText(chron, times, "", text, null, false, addon);
                    if (chron.size() > before) {
                        added++;
                        rememberGroupFileOrder(conversationId, text);
                    }
                }
            }
            if (!files.ok()) {
                log.warn("group ship sheets cid={} note={}", conversationId, files.note());
                return files.note() == null ? "" : files.note();
            }
            if (added == 0 && StringUtils.hasText(files.note())) {
                log.info("group ship sheets cid={} added=0 note={}", conversationId, files.note());
            } else if (added > 0) {
                log.info("group ship sheets cid={} added={}", conversationId, added);
            }
            return "";
        } catch (Exception ex) {
            log.warn("pull group space files failed cid={}: {}", conversationId, ex.getMessage());
            return "读取群发货单失败：" + ex.getMessage();
        }
    }

    /** 群文件解析出的订单写入收件箱，下次出表不再只靠当次群空间接口。 */
    private void rememberGroupFileOrder(String conversationId, String text) {
        try {
            Integer exists = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM robot_order_inbox
                     WHERE open_conversation_id = ? AND is_active = 1 AND content = ?
                    """, Integer.class, conversationId.trim(), text.trim());
            if (exists != null && exists > 0) {
                return;
            }
            collect(conversationId, "", text);
        } catch (Exception ex) {
            log.debug("remember group file order skipped: {}", ex.getMessage());
        }
    }

    /**
     * @param keepRepeat 群消息库里的重复 @ 要保留，便于修改之后再次发回原文时覆盖回去；
     *                   其他来源的相同正文视为同一条 @ 的副本，只留一次。
     */
    private void addWindowText(List<String> chron, String content, boolean keepRepeat) {
        addWindowText(chron, null, "", content, null, keepRepeat, AddonMarks.NONE);
    }

    private void addWindowText(List<String> chron, List<LocalDateTime> times, String content,
                               LocalDateTime collectedAt, boolean keepRepeat) {
        addWindowText(chron, times, "", content, collectedAt, keepRepeat, AddonMarks.NONE);
    }

    private void addWindowText(List<String> chron, List<LocalDateTime> times, String msgId, String content,
                               LocalDateTime collectedAt, boolean keepRepeat, AddonMarks addon) {
        if (!StringUtils.hasText(content)) {
            return;
        }
        String text = content.trim();
        if (OrderAddonIntent.isAddonOrder(text) || (addon != null && addon.excludes(msgId, text))) {
            return;
        }
        boolean keep = text.startsWith(OrderCorrectionAiAssist.MARK)
                || textParser.looksLikeOrderText(text)
                || (text.contains("收件人") && text.contains("地址"))
                || OrderWindowMerger.isCorrectionMessage(text)
                || OrderWindowMerger.looksLikeCorrection(text);
        if (!keep) {
            return;
        }
        if (!keepRepeat) {
            String key = text.replaceAll("\\s+", "");
            for (int i = 0; i < chron.size(); i++) {
                String existing = chron.get(i);
                if (existing == null) {
                    continue;
                }
                String existKey = existing.replaceAll("\\s+", "");
                if (key.equals(existKey) || (key.length() >= 1900 && existKey.startsWith(key))) {
                    if (times != null && collectedAt != null && i < times.size() && times.get(i) == null) {
                        times.set(i, collectedAt);
                    }
                    return;
                }
            }
        }
        chron.add(text);
        if (times != null) {
            times.add(collectedAt);
        }
    }

    /** 同客户（积分/发件人/收件人手机）只保留列表中最后一条。 */
    static List<String> keepLastPerCustomer(List<String> chron) {
        if (chron == null || chron.isEmpty()) {
            return List.of();
        }
        Map<String, String> last = new LinkedHashMap<>();
        for (String text : chron) {
            if (!StringUtils.hasText(text)) {
                continue;
            }
            last.put(OrderGroupChatPullService.customerKey(text), text);
        }
        return new ArrayList<>(last.values());
    }

    public void markConsumed(String openConversationId) {
        jdbc.update("""
                UPDATE robot_order_inbox SET consumed = 1
                 WHERE open_conversation_id = ? AND consumed = 0 AND is_active = 1
                """, openConversationId);
    }

    public void markSuccess(String openConversationId, String message) {
        String msg = message == null ? "" : message;
        if (msg.length() > 500) {
            msg = msg.substring(0, 500);
        }
        jdbc.update("""
                INSERT INTO robot_order_group_state
                  (open_conversation_id, last_success_at, last_success_msg, is_active)
                VALUES (?, NOW(), ?, 1)
                ON DUPLICATE KEY UPDATE
                  last_success_at = NOW(),
                  last_success_msg = VALUES(last_success_msg),
                  is_active = 1
                """, openConversationId, msg);
        markConsumed(openConversationId);
    }

    /**
     * 这段时间里已经记成加单的消息。普通报单、审单、下载 ERP 和一天汇总都要避开它们，
     * 包括收录时整理过、正文里已经不写「加单」的那一份。
     */
    private AddonMarks addonMarks(String conversationId, LocalDateTime start, LocalDateTime endExclusive) {
        AddonMarks marks = new AddonMarks();
        if (!StringUtils.hasText(conversationId) || start == null || endExclusive == null) {
            return marks;
        }
        Timestamp from = Timestamp.valueOf(start);
        Timestamp to = Timestamp.valueOf(endExclusive);
        String cid = conversationId.trim();
        readAddonMarks(marks, """
                SELECT IFNULL(msg_id, '') AS msg_id, content FROM robot_order_group_msg
                 WHERE open_conversation_id = ? AND is_active = 1
                   AND create_time >= ? AND create_time < ?
                """, cid, from, to);
        readAddonMarks(marks, """
                SELECT IFNULL(msg_id, '') AS msg_id, content FROM robot_order_inbox
                 WHERE open_conversation_id = ? AND is_active = 1
                   AND create_time >= ? AND create_time < ?
                """, cid, from, to);
        readAddonMarks(marks, """
                SELECT IFNULL(msg_id, '') AS msg_id, content FROM robot_message_log
                 WHERE open_conversation_id = ? AND direction = 'IN' AND is_active = 1
                   AND create_time >= ? AND create_time < ?
                """, cid, from, to);
        return marks;
    }

    private void readAddonMarks(AddonMarks marks, String sql, String conversationId, Timestamp from, Timestamp to) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(sql, conversationId, from, to);
            for (Map<String, Object> row : rows) {
                Object msgId = row.get("msg_id");
                Object content = row.get("content");
                marks.add(msgId == null ? "" : String.valueOf(msgId), content == null ? "" : String.valueOf(content));
            }
        } catch (Exception ex) {
            log.warn("load addon marks failed: {}", ex.getMessage());
        }
    }

    private static final class AddonMarks {
        static final AddonMarks NONE = new AddonMarks();
        private final java.util.Set<String> msgIds = new java.util.HashSet<>();
        private final java.util.Set<String> bodyKeys = new java.util.HashSet<>();

        void add(String msgId, String content) {
            if (!OrderAddonIntent.isAddonOrder(content)) {
                return;
            }
            if (StringUtils.hasText(msgId) && !"null".equals(msgId)) {
                msgIds.add(msgId.trim());
            }
            String key = OrderAddonIntent.orderBodyKey(content);
            if (StringUtils.hasText(key)) {
                bodyKeys.add(key);
            }
        }

        boolean excludes(String msgId, String text) {
            if (StringUtils.hasText(msgId) && msgIds.contains(msgId.trim())) {
                return true;
            }
            String key = OrderAddonIntent.orderBodyKey(text);
            return StringUtils.hasText(key) && bodyKeys.contains(key);
        }
    }
}
