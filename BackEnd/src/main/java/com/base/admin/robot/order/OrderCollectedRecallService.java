package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 群里撤回已经 @ 小灵通并收录的消息时，把这笔从收集、报单、审单、下载 ERP 里去掉。
 * 导出不读订单行，读的是群消息、收件箱和入站流水，所以这三处都要撤。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCollectedRecallService {

    private static final Pattern MSG_ID = Pattern.compile("msg[A-Za-z0-9+/=_-]{6,}");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> ID_KEYS = List.of(
            "msgId", "openMsgId", "openMessageId", "OpenMessageId", "messageId", "message_id",
            "recallMsgId", "open_msg_id", "processQueryKey", "ProcessQueryKey");

    private final JdbcTemplate jdbc;

    public static boolean looksLikeRecall(String msgtype, String unknownType, String text) {
        String type = (msgtype == null ? "" : msgtype).toLowerCase();
        String unknown = (unknownType == null ? "" : unknownType).toLowerCase();
        if (type.contains("recall") || type.contains("withdraw") || unknown.contains("recall")) {
            return true;
        }
        String body = text == null ? "" : text.trim();
        if (body.length() > 40) {
            return false;
        }
        return body.equals("撤回了一条消息")
                || body.startsWith("撤回了一条消息")
                || body.contains("撤回了一条消息")
                || body.contains("该消息已撤回");
    }

    /** 撤回回调如果另写了原消息 id，用原消息 id；否则用这次回调自己的 msgId。 */
    public static String recalledMessageId(String callbackMsgId, String text) {
        Matcher matcher = MSG_ID.matcher(text == null ? "" : text);
        if (matcher.find()) {
            return matcher.group();
        }
        return callbackMsgId == null ? "" : callbackMsgId.trim();
    }

    public static boolean eventLooksLikeRecall(String eventType, String json) {
        String type = eventType == null ? "" : eventType.toLowerCase();
        if (type.contains("recall") || type.contains("withdraw") || type.contains("撤回")) {
            return true;
        }
        if (!StringUtils.hasText(json)) {
            return false;
        }
        String body = json.toLowerCase();
        return body.contains("撤回") || body.contains("\"recall\"") || body.contains("message_recall");
    }

    public int withdrawEvent(String eventType, String json) {
        if (!eventLooksLikeRecall(eventType, json)) {
            return 0;
        }
        JsonNode root;
        try {
            root = StringUtils.hasText(json) ? JSON.readTree(json) : null;
        } catch (Exception ex) {
            log.warn("recall event is not json type={}: {}", eventType, ex.getMessage());
            return 0;
        }
        String cid = firstText(root, "openConversationId", "OpenConversationId", "conversationId", "conversation_id");
        Set<String> ids = new LinkedHashSet<>();
        collectIds(root, ids);
        int rows = 0;
        for (String id : ids) {
            rows += withdraw(cid, id);
        }
        return rows;
    }

    /** @return 撤掉的订单行数 */
    public int withdraw(String openConversationId, String msgId) {
        if (!StringUtils.hasText(msgId)) {
            return 0;
        }
        String id = msgId.trim();
        if (id.length() > 120) {
            id = id.substring(0, 120);
        }
        String cid = openConversationId == null ? "" : openConversationId.trim();
        String like = likeImagePieces(id);
        List<String> texts = loadTexts(cid, id, like);
        int lines = jdbc.update("""
                UPDATE robot_order_line
                   SET is_active = 0, update_time = NOW()
                 WHERE is_active = 1
                   AND (? = '' OR open_conversation_id = ?)
                   AND (source_msg_id = ? OR source_msg_id LIKE ? ESCAPE '\\\\')
                """, cid, cid, id, like);
        jdbc.update("""
                UPDATE robot_order_group_msg
                   SET is_active = 0
                 WHERE is_active = 1
                   AND (? = '' OR open_conversation_id = ?)
                   AND (msg_id = ? OR msg_id LIKE ? ESCAPE '\\\\')
                """, cid, cid, id, like);
        jdbc.update("""
                UPDATE robot_order_raw
                   SET is_active = 0
                 WHERE is_active = 1
                   AND (? = '' OR open_conversation_id = ?)
                   AND (msg_id = ? OR msg_id LIKE ? ESCAPE '\\\\')
                """, cid, cid, id, like);
        jdbc.update("""
                UPDATE robot_order_unmentioned
                   SET is_active = 0
                 WHERE is_active = 1
                   AND (? = '' OR open_conversation_id = ?)
                   AND (msg_id = ? OR msg_id LIKE ? ESCAPE '\\\\')
                """, cid, cid, id, like);
        jdbc.update("""
                UPDATE robot_order_inbox
                   SET is_active = 0
                 WHERE is_active = 1
                   AND (? = '' OR open_conversation_id = ?)
                   AND (msg_id = ? OR msg_id LIKE ? ESCAPE '\\\\')
                """, cid, cid, id, like);
        jdbc.update("""
                UPDATE robot_message_log
                   SET is_active = 0
                 WHERE direction = 'IN' AND is_active = 1
                   AND (? = '' OR open_conversation_id = ?)
                   AND (msg_id = ? OR msg_id LIKE ? ESCAPE '\\\\')
                """, cid, cid, id, like);
        for (String text : texts) {
            if (!StringUtils.hasText(text) || text.trim().length() < 20) {
                continue;
            }
            String body = text.trim();
            String logged = body.length() > 1900 ? body.substring(0, 1900) : body;
            jdbc.update("""
                    UPDATE robot_order_inbox
                       SET is_active = 0
                     WHERE is_active = 1 AND msg_id = ''
                       AND (? = '' OR open_conversation_id = ?)
                       AND content = ?
                    """, cid, cid, body);
            jdbc.update("""
                    UPDATE robot_message_log
                       SET is_active = 0
                     WHERE direction = 'IN' AND is_active = 1 AND msg_id = ''
                       AND (? = '' OR open_conversation_id = ?)
                       AND content = ?
                    """, cid, cid, logged);
        }
        deactivateEmptyBatches(cid, id, like);
        if (lines > 0) {
            log.info("withdrew collected order cid={} msgId={} lines={}", cid, id, lines);
        }
        return lines;
    }

    /** 钉钉撤回通知常常不带原消息 id，就撤这个人在本群最近一笔还有效的收录。 */
    public int withdrawLatest(String openConversationId, String staffId) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(staffId)) {
            return 0;
        }
        String cid = openConversationId.trim();
        String staff = staffId.trim();
        List<String> ids = jdbc.query("""
                SELECT source_msg_id FROM robot_order_line
                 WHERE is_active = 1 AND open_conversation_id = ? AND staff_id = ?
                   AND source_msg_id <> ''
                 ORDER BY id DESC
                 LIMIT 1
                """, (rs, i) -> rs.getString(1), cid, staff);
        if (ids.isEmpty() || !StringUtils.hasText(ids.get(0))) {
            return 0;
        }
        return withdraw(cid, rootMessageId(ids.get(0)));
    }

    /** 个人撤回事件的消息号和机器人回调 msgId 不一致时，用原文对上那一笔。 */
    public int withdrawByContent(String openConversationId, String content) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(content)) {
            return 0;
        }
        String body = content.trim();
        if (body.length() < 20) {
            return 0;
        }
        String cid = openConversationId.trim();
        List<String> ids = jdbc.query("""
                SELECT msg_id FROM robot_order_group_msg
                 WHERE is_active = 1 AND open_conversation_id = ? AND content = ? AND msg_id <> ''
                 ORDER BY id DESC LIMIT 1
                """, (rs, i) -> rs.getString(1), cid, body);
        if (ids.isEmpty() || !StringUtils.hasText(ids.get(0))) {
            ids = jdbc.query("""
                    SELECT msg_id FROM robot_order_raw
                     WHERE is_active = 1 AND open_conversation_id = ? AND content = ? AND msg_id <> ''
                     ORDER BY id DESC LIMIT 1
                    """, (rs, i) -> rs.getString(1), cid, body);
        }
        if (ids.isEmpty() || !StringUtils.hasText(ids.get(0))) {
            return 0;
        }
        return withdraw(cid, rootMessageId(ids.get(0)));
    }

    static String rootMessageId(String msgId) {
        String id = msgId == null ? "" : msgId.trim();
        int cut = id.indexOf("-img-");
        return cut > 0 ? id.substring(0, cut) : id;
    }

    private void deactivateEmptyBatches(String cid, String msgId, String like) {
        List<Long> batchIds = jdbc.query("""
                SELECT DISTINCT batch_id FROM robot_order_line
                 WHERE (? = '' OR open_conversation_id = ?)
                   AND (source_msg_id = ? OR source_msg_id LIKE ? ESCAPE '\\\\')
                """, (rs, i) -> rs.getLong(1), cid, cid, msgId, like);
        for (Long batchId : batchIds) {
            if (batchId == null || batchId <= 0) {
                continue;
            }
            Integer left = jdbc.queryForObject("""
                    SELECT COUNT(1) FROM robot_order_line WHERE batch_id = ? AND is_active = 1
                    """, Integer.class, batchId);
            if (left == null || left == 0) {
                jdbc.update("UPDATE robot_order_batch SET is_active = 0 WHERE id = ? AND is_active = 1", batchId);
            }
        }
    }

    private List<String> loadTexts(String cid, String msgId, String like) {
        Set<String> texts = new LinkedHashSet<>();
        texts.addAll(jdbc.query("""
                SELECT content FROM robot_order_group_msg
                 WHERE (? = '' OR open_conversation_id = ?)
                   AND (msg_id = ? OR msg_id LIKE ? ESCAPE '\\\\')
                """, (rs, i) -> rs.getString(1), cid, cid, msgId, like));
        texts.addAll(jdbc.query("""
                SELECT content FROM robot_order_raw
                 WHERE (? = '' OR open_conversation_id = ?)
                   AND (msg_id = ? OR msg_id LIKE ? ESCAPE '\\\\')
                """, (rs, i) -> rs.getString(1), cid, cid, msgId, like));
        return new ArrayList<>(texts);
    }

    static String likeImagePieces(String msgId) {
        return msgId.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "-img-%";
    }

    private static String firstText(JsonNode root, String... names) {
        if (root == null) {
            return "";
        }
        for (String name : names) {
            JsonNode node = root.get(name);
            if (node != null && node.isTextual() && StringUtils.hasText(node.asText())) {
                return node.asText().trim();
            }
        }
        JsonNode data = root.get("data");
        if (data != null && data.isObject()) {
            return firstText(data, names);
        }
        return "";
    }

    private static void collectIds(JsonNode node, Set<String> ids) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                if (ID_KEYS.contains(entry.getKey()) && entry.getValue().isTextual()
                        && StringUtils.hasText(entry.getValue().asText())) {
                    ids.add(entry.getValue().asText().trim());
                } else {
                    collectIds(entry.getValue(), ids);
                }
            });
            return;
        }
        if (node.isArray()) {
            node.forEach(child -> collectIds(child, ids));
        }
    }
}
