package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 登录有效时，把三个下单群登记进群档案。玛挪亚如果还没被 @ 过，撤回监听就找不到它。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderGroupProfileSync {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;
    private final OrderDwsAuthService authService;
    private final OrderGroupChatPullService chatPullService;
    private final OrderImportProperties properties;

    public void ensureKnownGroups() {
        if (!properties.isChatPullEnabled()) {
            return;
        }
        OrderDwsAuthService.Status status = authService.check();
        if (!status.authenticated()) {
            return;
        }
        String dws = chatPullService.resolveDwsExecutable();
        if (!StringUtils.hasText(dws)) {
            return;
        }
        for (String title : OrderKnownGroups.TITLES) {
            if (alreadyStored(title)) {
                continue;
            }
            String raw = authService.run(dws, List.of(
                    "chat", "+chat-search", "--query", title, "--format", "json"));
            String cid = pickConversationId(raw, title);
            if (!StringUtils.hasText(cid)) {
                log.warn("order group not found title={}", title);
                continue;
            }
            upsert(cid, title);
            log.info("order group registered title={} cid={}", title, cid);
        }
    }

    private boolean alreadyStored(String title) {
        try {
            Integer n = jdbc.queryForObject("""
                    SELECT COUNT(1) FROM robot_group_profile
                     WHERE is_active = 1 AND enabled = 1 AND title = ?
                    """, Integer.class, title);
            return n != null && n > 0;
        } catch (Exception ex) {
            log.warn("check order group title failed: {}", ex.getMessage());
            return false;
        }
    }

    private void upsert(String conversationId, String title) {
        jdbc.update("""
                INSERT INTO robot_group_profile
                  (open_conversation_id, title, enabled, joined_at, is_active)
                VALUES (?, ?, 1, NOW(), 1)
                ON DUPLICATE KEY UPDATE
                  title = IF(VALUES(title) <> '', VALUES(title), title),
                  update_time = NOW(), is_active = 1, enabled = 1
                """, conversationId, title);
    }

    static String pickConversationId(String raw, String title) {
        if (!StringUtils.hasText(raw) || !StringUtils.hasText(title)) {
            return "";
        }
        int start = raw.indexOf('{');
        int array = raw.indexOf('[');
        int from = start < 0 ? array : (array < 0 ? start : Math.min(start, array));
        if (from < 0) {
            return "";
        }
        try {
            JsonNode root = JSON.readTree(raw.substring(from));
            List<Hit> hits = new ArrayList<>();
            collect(root, hits);
            String exact = "";
            int exactCount = 0;
            for (Hit hit : hits) {
                if (title.equals(hit.title())) {
                    exactCount++;
                    exact = hit.cid();
                }
            }
            if (exactCount == 1) {
                return exact;
            }
            if (exactCount > 1) {
                return "";
            }
            String partial = "";
            int partialCount = 0;
            for (Hit hit : hits) {
                if (hit.title().contains(title) || title.contains(hit.title())) {
                    partialCount++;
                    partial = hit.cid();
                }
            }
            return partialCount == 1 ? partial : "";
        } catch (Exception ex) {
            return "";
        }
    }

    private static void collect(JsonNode node, List<Hit> hits) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            node.forEach(child -> collect(child, hits));
            return;
        }
        if (!node.isObject()) {
            return;
        }
        String title = first(node, "title", "name", "conversationTitle", "groupName");
        String cid = first(node, "openConversationId", "conversationId", "open_conversation_id", "cid");
        if (StringUtils.hasText(title) && StringUtils.hasText(cid)) {
            hits.add(new Hit(title.trim(), cid.trim()));
        }
        node.fields().forEachRemaining(entry -> collect(entry.getValue(), hits));
    }

    private static String first(JsonNode node, String... names) {
        for (String name : names) {
            JsonNode value = node.get(name);
            if (value != null && value.isTextual() && StringUtils.hasText(value.asText())) {
                return value.asText();
            }
        }
        return "";
    }

    private record Hit(String title, String cid) {
    }
}
