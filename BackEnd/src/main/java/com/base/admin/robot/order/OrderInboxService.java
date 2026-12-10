package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导单汇总窗口与本地兜底收录。
 * <p>窗口：上次导单成功时间 → 现在；若从未成功，则用机器人进群时间（群档案 create_time / joined_at）。
 * 主数据源是主动拉群消息；inbox / message_log 仅作兜底。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderInboxService {

    private final JdbcTemplate jdbc;
    private final OrderTextParser textParser;
    private final OrderGroupChatPullService groupChatPullService;

    public void collect(String openConversationId, String staffId, String content) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(content)) {
            return;
        }
        boolean orderLike = textParser.looksLikeOrderText(content)
                || (content.contains("收件人") && content.contains("地址"));
        if (!orderLike) {
            return;
        }
        String body = content.trim();
        if (body.length() > 20000) {
            body = body.substring(0, 20000);
        }
        jdbc.update("""
                INSERT INTO robot_order_inbox
                  (open_conversation_id, staff_id, content, consumed, create_time, is_active)
                VALUES (?, ?, ?, 0, NOW(), 1)
                """, openConversationId.trim(),
                staffId == null ? "" : staffId.trim(),
                body);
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

    /** 优先主动拉群消息，本地 inbox/流水作兜底合并；同客户以最后出现的文本为准。 */
    public WindowLoad loadWindowTexts(String openConversationId) {
        LocalDateTime start = windowStart(openConversationId);
        List<String> chron = new ArrayList<>();
        String pullNote = "";
        boolean pullOk = false;
        try {
            OrderGroupChatPullService.PullResult pull = groupChatPullService.pullOrderTexts(openConversationId, start);
            pullNote = pull.note() == null ? "" : pull.note();
            pullOk = pull.ok();
            if (pull.orderTexts() != null) {
                chron.addAll(pull.orderTexts());
            }
        } catch (Exception ex) {
            pullNote = "拉群消息异常：" + ex.getMessage();
            log.warn("pull order texts failed: {}", ex.getMessage());
        }

        Timestamp startTs = Timestamp.valueOf(start);
        try {
            List<String> inbox = jdbc.query("""
                    SELECT content FROM robot_order_inbox
                     WHERE open_conversation_id = ? AND is_active = 1 AND consumed = 0
                       AND create_time >= ?
                     ORDER BY id ASC
                    """, (rs, i) -> rs.getString(1), openConversationId, startTs);
            for (String c : inbox) {
                if (StringUtils.hasText(c) && textParser.looksLikeOrderText(c)) {
                    chron.add(c.trim());
                }
            }
        } catch (Exception ex) {
            log.warn("load order inbox failed: {}", ex.getMessage());
        }
        try {
            List<String> logs = jdbc.query("""
                    SELECT content FROM robot_message_log
                     WHERE open_conversation_id = ? AND direction = 'IN'
                       AND create_time >= ?
                     ORDER BY id ASC
                    """, (rs, i) -> rs.getString(1), openConversationId, startTs);
            for (String c : logs) {
                if (StringUtils.hasText(c) && textParser.looksLikeOrderText(c)) {
                    chron.add(c.trim());
                }
            }
        } catch (Exception ex) {
            log.warn("load order message log failed: {}", ex.getMessage());
        }
        return new WindowLoad(keepLastPerCustomer(chron), start, pullNote, pullOk);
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
}
