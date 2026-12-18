package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 保存钉钉机器人回调投递到本应用的群消息，供「生成发货单」按时间窗读取。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderGroupMessageStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public void remember(String openConversationId, String msgId, String staffId, String senderNick,
                         String senderType, String content, Long createAt) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(content)) {
            return;
        }
        String body = content.trim();
        if (body.length() > 20000) {
            body = body.substring(0, 20000);
        }
        String id = StringUtils.hasText(msgId) ? msgId.trim() : UUID.randomUUID().toString().replace("-", "");
        if (id.length() > 128) {
            id = id.substring(0, 128);
        }
        String nick = senderNick == null ? "" : senderNick.trim();
        if (nick.length() > 128) {
            nick = nick.substring(0, 128);
        }
        try {
            jdbc.update("""
                    INSERT INTO robot_order_group_msg
                      (open_conversation_id, msg_id, staff_id, sender_nick, sender_type, content, create_at, is_active)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 1)
                    ON DUPLICATE KEY UPDATE content = VALUES(content), is_active = 1
                    """,
                    openConversationId.trim(),
                    id,
                    staffId == null ? "" : staffId.trim(),
                    nick,
                    StringUtils.hasText(senderType) ? senderType.trim() : "user",
                    body,
                    createAt == null ? 0L : createAt);
        } catch (Exception ex) {
            log.warn("store group message failed cid={}: {}", openConversationId, ex.getMessage());
        }
    }

    /** 收录时间改到指定时刻。列表和下载 ERP 都读 create_time。 */
    public void stampTime(String openConversationId, String msgId, LocalDateTime collectedAt) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(msgId) || collectedAt == null) {
            return;
        }
        long millis = collectedAt.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        jdbc.update("""
                UPDATE robot_order_group_msg
                   SET create_time = ?, create_at = ?
                 WHERE open_conversation_id = ? AND msg_id = ? AND is_active = 1
                """, Timestamp.valueOf(collectedAt), millis, openConversationId.trim(), msgId.trim());
    }

    public void stampSender(String openConversationId, String msgId, String senderNick) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(msgId)) {
            return;
        }
        String nick = senderNick == null ? "" : senderNick.trim();
        if (nick.length() > 128) {
            nick = nick.substring(0, 128);
        }
        jdbc.update("""
                UPDATE robot_order_group_msg
                   SET sender_nick = ?
                 WHERE open_conversation_id = ? AND msg_id = ? AND is_active = 1
                """, nick, openConversationId.trim(), msgId.trim());
    }

    public record TimedContent(String msgId, String content, LocalDateTime collectedAt) {
    }

    /** 指定时间段内已记录的消息正文，含起点、不含终点。 */
    public List<String> listRangeContents(String openConversationId, LocalDateTime start, LocalDateTime endExclusive) {
        List<String> out = new ArrayList<>();
        for (TimedContent item : listRangeTimed(openConversationId, start, endExclusive)) {
            out.add(item.content());
        }
        return out;
    }

    /** 与 {@link #listRangeContents} 相同的消息，并带上入库时间。 */
    public List<TimedContent> listRangeTimed(String openConversationId, LocalDateTime start, LocalDateTime endExclusive) {
        List<TimedContent> out = new ArrayList<>();
        if (!StringUtils.hasText(openConversationId) || start == null || endExclusive == null) {
            return out;
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT msg_id, sender_nick, sender_type, content, create_time
                  FROM robot_order_group_msg
                 WHERE open_conversation_id = ? AND is_active = 1
                   AND create_time >= ? AND create_time < ?
                 ORDER BY create_time ASC, id ASC
                """, openConversationId.trim(), Timestamp.valueOf(start), Timestamp.valueOf(endExclusive));
        for (Map<String, Object> row : rows) {
            String nick = String.valueOf(row.getOrDefault("sender_nick", ""));
            String type = String.valueOf(row.getOrDefault("sender_type", "user"));
            String content = String.valueOf(row.getOrDefault("content", "")).trim();
            if (!StringUtils.hasText(content)) {
                continue;
            }
            String nickLower = nick.toLowerCase();
            String typeLower = type.toLowerCase();
            if (typeLower.contains("bot") || typeLower.contains("robot")
                    || nick.contains("小灵通") || nick.contains("机器人") || nickLower.contains("webhook")) {
                continue;
            }
            Object rawTime = row.get("create_time");
            LocalDateTime collectedAt = rawTime instanceof Timestamp ts ? ts.toLocalDateTime()
                    : rawTime instanceof LocalDateTime time ? time : null;
            String msgId = String.valueOf(row.getOrDefault("msg_id", "")).trim();
            if ("null".equals(msgId)) {
                msgId = "";
            }
            out.add(new TimedContent(msgId, content, collectedAt));
        }
        return out;
    }

    /**
     * 时间窗内机器人已收到的 @ 消息正文，按入库顺序返回。
     * 每日定时采集与「生成发货单」都从这里取上次成功之后的全部记录。
     */
    public List<String> listWindowContents(String openConversationId, LocalDateTime windowStart) {
        List<String> out = new ArrayList<>();
        if (!StringUtils.hasText(openConversationId) || windowStart == null) {
            return out;
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT sender_nick, sender_type, content
                  FROM robot_order_group_msg
                 WHERE open_conversation_id = ? AND is_active = 1
                   AND create_time >= ?
                 ORDER BY create_time ASC, id ASC
                """, openConversationId.trim(), Timestamp.valueOf(windowStart));
        for (Map<String, Object> row : rows) {
            String nick = String.valueOf(row.getOrDefault("sender_nick", ""));
            String type = String.valueOf(row.getOrDefault("sender_type", "user"));
            String content = String.valueOf(row.getOrDefault("content", "")).trim();
            if (!StringUtils.hasText(content)) {
                continue;
            }
            String nickLower = nick.toLowerCase();
            String typeLower = type.toLowerCase();
            if (typeLower.contains("bot") || typeLower.contains("robot")
                    || nick.contains("小灵通") || nick.contains("机器人") || nickLower.contains("webhook")) {
                continue;
            }
            out.add(content);
        }
        return out;
    }

    /** 时间窗内机器人已收到的群消息，转成与拉群解析一致的 JSON。 */
    public String loadWindowJson(String openConversationId, LocalDateTime windowStart) {
        if (!StringUtils.hasText(openConversationId) || windowStart == null) {
            return "{\"messages\":[]}";
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT staff_id, sender_nick, sender_type, content, create_at, create_time
                  FROM robot_order_group_msg
                 WHERE open_conversation_id = ? AND is_active = 1
                   AND create_time >= ?
                 ORDER BY id ASC
                """, openConversationId.trim(), Timestamp.valueOf(windowStart));
        ObjectNode root = objectMapper.createObjectNode();
        ArrayNode messages = root.putArray("messages");
        for (Map<String, Object> row : rows) {
            ObjectNode msg = messages.addObject();
            msg.put("text", String.valueOf(row.getOrDefault("content", "")));
            msg.put("senderStaffId", String.valueOf(row.getOrDefault("staff_id", "")));
            msg.put("senderNick", String.valueOf(row.getOrDefault("sender_nick", "")));
            msg.put("senderType", String.valueOf(row.getOrDefault("sender_type", "user")));
            Object createAt = row.get("create_at");
            long ms = 0L;
            if (createAt instanceof Number n) {
                ms = n.longValue();
            }
            if (ms <= 0 && row.get("create_time") instanceof Timestamp ts) {
                ms = ts.getTime();
            }
            msg.put("createTime", ms);
        }
        return root.toString();
    }
}
