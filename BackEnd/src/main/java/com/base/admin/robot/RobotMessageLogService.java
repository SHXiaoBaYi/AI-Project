package com.base.admin.robot;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class RobotMessageLogService {

    private final JdbcTemplate jdbc;

    public void logIn(String staffId, String conversationId, String conversationType,
                      String intentCode, String content) {
        logIn(staffId, conversationId, conversationType, intentCode, content, "");
    }

    public void logIn(String staffId, String conversationId, String conversationType,
                      String intentCode, String content, String msgId) {
        insert("IN", staffId, conversationId, conversationType, intentCode, content, true, "", msgId);
    }

    /** 手动补录或改收录时间时，把同一段入站原文的时间对齐。 */
    public void stampInbound(String conversationId, String content, LocalDateTime collectedAt) {
        if (!StringUtils.hasText(conversationId) || !StringUtils.hasText(content) || collectedAt == null) {
            return;
        }
        String c = content.trim();
        if (c.length() > 1900) {
            c = c.substring(0, 1900);
        }
        jdbc.update("""
                UPDATE robot_message_log
                   SET create_time = ?
                 WHERE direction = 'IN' AND open_conversation_id = ? AND content = ?
                """, Timestamp.valueOf(collectedAt), conversationId.trim(), c);
    }

    public void logOut(String staffId, String conversationId, String conversationType,
                       String intentCode, String content, boolean success, String error) {
        insert("OUT", staffId, conversationId, conversationType, intentCode, content, success, error, "");
    }

    private void insert(String direction, String staffId, String conversationId, String conversationType,
                        String intentCode, String content, boolean success, String error, String msgId) {
        String c = content == null ? "" : content;
        if (c.length() > 1900) {
            c = c.substring(0, 1900);
        }
        String e = error == null ? "" : error;
        if (e.length() > 480) {
            e = e.substring(0, 480);
        }
        String mid = msgId == null ? "" : msgId.trim();
        if (mid.length() > 128) {
            mid = mid.substring(0, 128);
        }
        jdbc.update("""
                INSERT INTO robot_message_log (direction, staff_id, open_conversation_id, msg_id, conversation_type,
                  intent_code, content, success, error_msg, is_active)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                """, direction,
                staffId == null ? "" : staffId,
                conversationId == null ? "" : conversationId,
                mid,
                conversationType == null ? "1" : conversationType,
                intentCode == null ? "" : intentCode,
                c, success ? 1 : 0, e);
    }
}
