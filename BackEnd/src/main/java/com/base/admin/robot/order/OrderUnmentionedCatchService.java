package com.base.admin.robot.order;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 下单群里没 @ 的订单文字先记下。对方只 @、没有正文时，回看这个人最近 2 条并入库。
 * 回调里没有图片时，再补这个人刚发到群文件里的订单截图。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderUnmentionedCatchService {

    static final int LOOKBACK = 2;

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final OrderInboxService orderInboxService;
    private final OrderGroupMessageStore orderGroupMessageStore;
    private final OrderStructuredStoreService orderStructuredStoreService;
    private final OrderTextParser textParser;
    private final OrderGroupMentionCollector groupMentionCollector;

    /** 单测可不注入。只在纯 @ 且回调里没有图片时，去群文件补订单截图。 */
    @Autowired(required = false)
    private OrderGroupFilePullService groupFilePullService;

    public void holdSeen(String openConversationId, String msgId, String staffId, String senderNick,
                         Long createAt, boolean file, String fileName, List<String> blocks, String rawText) {
        if (file) {
            String json = "[]";
            try {
                json = objectMapper.writeValueAsString(blocks == null ? List.of() : blocks);
            } catch (Exception ignored) {
                json = rawText == null ? "" : rawText;
            }
            hold(openConversationId, msgId, staffId, senderNick, createAt, "FILE", fileName, json);
            return;
        }
        hold(openConversationId, msgId, staffId, senderNick, createAt, "TEXT", "", rawText);
    }

    public void hold(String openConversationId, String msgId, String staffId, String senderNick,
                     Long createAt, String kind, String fileName, String content) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(msgId)) {
            return;
        }
        String body = content == null ? "" : content.trim();
        if (body.length() > 20000) {
            body = body.substring(0, 20000);
        }
        if ("FILE".equals(kind) && StringUtils.hasText(fileName) && alreadyCaughtFile(openConversationId, fileName)) {
            return;
        }
        String nick = senderNick == null ? "" : senderNick.trim();
        if (nick.length() > 128) {
            nick = nick.substring(0, 128);
        }
        String name = fileName == null ? "" : fileName.trim();
        if (name.length() > 255) {
            name = name.substring(0, 255);
        }
        try {
            jdbc.update("""
                    INSERT INTO robot_order_unmentioned
                      (open_conversation_id, msg_id, staff_id, sender_nick, kind, file_name, content,
                       consumed, create_at, is_active)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, 1)
                    ON DUPLICATE KEY UPDATE
                      content = IF(consumed = 1, content, VALUES(content)),
                      file_name = IF(consumed = 1, file_name, VALUES(file_name)),
                      kind = IF(consumed = 1, kind, VALUES(kind))
                    """,
                    openConversationId.trim(),
                    msgId.trim(),
                    staffId == null ? "" : staffId.trim(),
                    nick,
                    "FILE".equals(kind) ? "FILE" : "TEXT",
                    name,
                    body,
                    createAt == null ? 0L : createAt);
        } catch (Exception ex) {
            log.warn("hold unmentioned message failed cid={}: {}", openConversationId, ex.getMessage());
        }
    }

    /**
     * 纯 @、没有正文。只回看该发送人最近 {@link #LOOKBACK} 条已经收到的消息并收录。
     */
    public record BareAtResult(int collected, String note) {
    }

    public BareAtResult collectOnBareAt(String openConversationId, String staffId, String senderNick) {
        if (!StringUtils.hasText(openConversationId)) {
            return new BareAtResult(0, "");
        }
        List<Held> held = loadLatest(openConversationId, staffId, senderNick, LOOKBACK);
        int collected = 0;
        for (Held row : held) {
            collected += commitHeld(openConversationId, row);
            markConsumed(row.id());
        }
        if (collected == 0) {
            collected += collectRecentImages(openConversationId, staffId);
        }
        if (collected > 0) {
            log.info("bare @ collected unmentioned cid={} staff={} rows={}", openConversationId, staffId, collected);
        }
        return new BareAtResult(collected, "");
    }

    /** 图片先发、再单独 @ 时，回调里没有这张图。群文件里最近的截图按文字订单同一条路径收录。 */
    private int collectRecentImages(String openConversationId, String staffId) {
        if (groupFilePullService == null || groupMentionCollector == null || !StringUtils.hasText(staffId)) {
            return 0;
        }
        OrderGroupFilePullService.SenderPull images = groupFilePullService.latestSenderImages(
                openConversationId, staffId, LOOKBACK);
        if (images == null || images.files() == null || images.files().isEmpty()) {
            return 0;
        }
        int collected = 0;
        for (OrderGroupFilePullService.CaughtFile file : images.files()) {
            if (file == null || !StringUtils.hasText(file.orderText()) || !StringUtils.hasText(file.fileId())) {
                continue;
            }
            String msgId = "img-" + file.fileId().trim();
            if (msgId.length() > 128) {
                msgId = msgId.substring(msgId.length() - 128);
            }
            if (alreadySavedRaw(openConversationId, msgId)) {
                continue;
            }
            int lines = groupMentionCollector.collectMentionedText(
                    openConversationId, staffId, file.orderText(), msgId, true);
            if (lines >= 0) {
                collected++;
            }
        }
        return collected;
    }

    private boolean alreadySavedRaw(String openConversationId, String msgId) {
        try {
            Integer n = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM robot_order_raw
                     WHERE open_conversation_id = ? AND msg_id = ? AND is_active = 1
                    """, Integer.class, openConversationId.trim(), msgId);
            return n != null && n > 0;
        } catch (Exception ex) {
            return false;
        }
    }

    static int spaceSlots(int heldCount) {
        return Math.max(0, LOOKBACK - Math.max(0, heldCount));
    }

    /** 已经解析出正文的文件才占用群文件补录名额。空文件和普通文字不挡住补录。 */
    static boolean blocksSpaceBackfill(String kind, String content) {
        if (!"FILE".equals(kind)) {
            return false;
        }
        String body = content == null ? "" : content.trim();
        return StringUtils.hasText(body) && !"[]".equals(body);
    }

    static boolean collectable(String kind, String content, boolean orderLike) {
        if (!StringUtils.hasText(content)) {
            return false;
        }
        if ("FILE".equals(kind)) {
            return true;
        }
        return orderLike;
    }

    private int commitHeld(String openConversationId, Held row) {
        boolean file = "FILE".equals(row.kind());
        String content = row.content() == null ? "" : row.content();
        if (file) {
            List<String> blocks = readBlocks(content);
            int n = 0;
            int i = 0;
            for (String block : blocks) {
                n += commitText(openConversationId, row.staffId(), row.senderNick(),
                        row.msgId() + "-" + i, "FILE", row.fileName(), block, true);
                i++;
            }
            return n;
        }
        return commitText(openConversationId, row.staffId(), row.senderNick(), row.msgId(),
                "TEXT", "", content, false);
    }

    private int commitText(String openConversationId, String staffId, String senderNick, String msgId,
                           String kind, String fileName, String content, boolean file) {
        if (!StringUtils.hasText(content)) {
            return 0;
        }
        if (!file && groupMentionCollector != null) {
            String prepared = groupMentionCollector.prepareMentionText(content);
            if (!StringUtils.hasText(prepared) || OrderGroupMentionCollector.isShortCommand(prepared)) {
                return 0;
            }
            content = prepared;
        }
        boolean orderLike = textParser != null && (textParser.looksLikeOrderText(content)
                || (content.contains("收件人") && content.contains("地址")));
        if (!collectable(kind, content, orderLike)) {
            return 0;
        }
        String nick = senderNick == null ? "" : senderNick;
        orderGroupMessageStore.remember(openConversationId, msgId, staffId, nick, "user", content, null);
        orderInboxService.collectParsed(openConversationId, staffId, content);
        orderStructuredStoreService.saveRawAndLines("COLLECT", file ? "group_file" : "group_text", "2",
                openConversationId, staffId, msgId, file ? "FILE" : "TEXT",
                fileName == null ? "" : fileName, content, true);
        return 1;
    }

    private List<String> readBlocks(String content) {
        if (!StringUtils.hasText(content)) {
            return List.of();
        }
        String trimmed = content.trim();
        if (trimmed.startsWith("[")) {
            try {
                List<String> blocks = objectMapper.readValue(trimmed, new TypeReference<List<String>>() {
                });
                List<String> out = new ArrayList<>();
                if (blocks != null) {
                    for (String block : blocks) {
                        if (StringUtils.hasText(block)) {
                            out.add(block.trim());
                        }
                    }
                }
                return out;
            } catch (Exception ignored) {
                // 按一整段订单文本收录
            }
        }
        return List.of(trimmed);
    }

    private List<Held> loadLatest(String openConversationId, String staffId, String senderNick, int limit) {
        String staff = staffId == null ? "" : staffId.trim();
        String nick = senderNick == null ? "" : senderNick.trim();
        try {
            return jdbc.query("""
                    SELECT id, msg_id, staff_id, sender_nick, kind, file_name, content
                      FROM robot_order_unmentioned
                     WHERE open_conversation_id = ? AND consumed = 0 AND is_active = 1
                       AND (staff_id = ? OR (? = '' AND sender_nick = ? AND sender_nick <> ''))
                     ORDER BY create_at DESC, id DESC
                     LIMIT ?
                    """, (rs, i) -> new Held(rs.getLong("id"), rs.getString("msg_id"), rs.getString("staff_id"),
                    rs.getString("sender_nick"), rs.getString("kind"), rs.getString("file_name"),
                    rs.getString("content")), openConversationId.trim(), staff, staff, nick, limit);
        } catch (Exception ex) {
            log.warn("load unmentioned failed cid={}: {}", openConversationId, ex.getMessage());
            return List.of();
        }
    }

    private void markConsumed(long id) {
        try {
            jdbc.update("UPDATE robot_order_unmentioned SET consumed = 1 WHERE id = ?", id);
        } catch (Exception ex) {
            log.debug("mark unmentioned consumed failed: {}", ex.getMessage());
        }
    }

    private void markConsumedByMsg(String openConversationId, String msgId) {
        try {
            jdbc.update("""
                    UPDATE robot_order_unmentioned SET consumed = 1
                     WHERE open_conversation_id = ? AND msg_id = ?
                    """, openConversationId.trim(), msgId);
        } catch (Exception ex) {
            log.debug("mark unmentioned by msg failed: {}", ex.getMessage());
        }
    }

    private boolean alreadyCaughtFile(String openConversationId, String fileName) {
        if (!StringUtils.hasText(fileName)) {
            return false;
        }
        try {
            Integer n = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM robot_order_unmentioned
                     WHERE open_conversation_id = ? AND file_name = ? AND consumed = 1 AND is_active = 1
                       AND content <> '' AND content <> '[]'
                       AND create_time >= DATE_SUB(NOW(), INTERVAL 1 DAY)
                    """, Integer.class, openConversationId.trim(), fileName.trim());
            return n != null && n > 0;
        } catch (Exception ex) {
            return false;
        }
    }

    private record Held(long id, String msgId, String staffId, String senderNick, String kind,
                        String fileName, String content) {
    }
}
