package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 听下单群里人工右键撤回。企业机器人收消息连接不会推这个动作，
 * 用已登录的钉钉身份订阅 user_im_message_recall_group。只撤已经 @ 小灵通并收录的那条。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderGroupRecallWatch {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;
    private final OrderCollectedRecallService recallService;
    private final OrderImportProperties properties;
    private final OrderGroupChatPullService chatPullService;

    private final Map<String, Process> running = new ConcurrentHashMap<>();

    @Scheduled(fixedDelay = 60_000, initialDelay = 20_000)
    public void reconcile() {
        if (!properties.isChatPullEnabled()) {
            return;
        }
        String dws = chatPullService.resolveDwsExecutable();
        if (!StringUtils.hasText(dws) || ("dws".equals(dws) && !commandExists(dws))) {
            return;
        }
        List<String> groups;
        try {
            groups = jdbc.query("""
                    SELECT open_conversation_id FROM robot_group_profile
                     WHERE is_active = 1 AND enabled = 1 AND title LIKE '%下单%'
                    """, (rs, i) -> rs.getString(1));
        } catch (Exception ex) {
            log.warn("list order groups for recall watch failed: {}", ex.getMessage());
            return;
        }
        for (String cid : groups) {
            if (!StringUtils.hasText(cid)) {
                continue;
            }
            String id = cid.trim();
            Process current = running.get(id);
            if (current != null && current.isAlive()) {
                continue;
            }
            start(dws, id);
        }
    }

    @PreDestroy
    public void stop() {
        running.values().forEach(process -> {
            process.destroy();
        });
        running.clear();
    }

    private void start(String dws, String conversationId) {
        try {
            ProcessBuilder builder = new ProcessBuilder(
                    dws, "event", "consume", "user_im_message_recall_group",
                    "--group", conversationId,
                    "--flatten", "-f", "ndjson");
            builder.redirectErrorStream(true);
            enrich(builder);
            Process process = builder.start();
            running.put(conversationId, process);
            log.info("watching group message recall cid={}", conversationId);
            Thread thread = new Thread(() -> read(conversationId, process), "order-recall-" + conversationId.hashCode());
            thread.setDaemon(true);
            thread.start();
        } catch (Exception ex) {
            log.warn("start group recall watch failed cid={}: {}", conversationId, ex.getMessage());
        }
    }

    private void read(String conversationId, Process process) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String msgId = recalledMessageId(line);
                if (!StringUtils.hasText(msgId)) {
                    if (line.contains("ready") || line.contains("error") || line.contains("Error")) {
                        log.info("group recall watch cid={} {}", conversationId, trim(line));
                    }
                    continue;
                }
                String cid = conversationId(line);
                if (!StringUtils.hasText(cid)) {
                    cid = conversationId;
                }
                int rows = recallService.withdraw(cid, msgId);
                if (rows == 0) {
                    rows = recallService.withdrawByContent(cid, content(line));
                }
                log.info("group message recalled cid={} msgId={} rows={}", cid, msgId, rows);
            }
        } catch (Exception ex) {
            log.warn("group recall watch read failed cid={}: {}", conversationId, ex.getMessage());
        } finally {
            running.remove(conversationId, process);
            if (process.isAlive()) {
                process.destroy();
            }
        }
    }

    static String recalledMessageId(String line) {
        JsonNode node = parse(line);
        if (node == null || !isRecall(node)) {
            return "";
        }
        return first(node, "message_id", "messageId", "msgId", "openMessageId");
    }

    private static String conversationId(String line) {
        JsonNode node = parse(line);
        return node == null ? "" : first(node, "conversation_id", "conversationId", "openConversationId");
    }

    private static String content(String line) {
        JsonNode node = parse(line);
        return node == null ? "" : first(node, "content", "text");
    }

    private static boolean isRecall(JsonNode node) {
        String type = first(node, "type", "event_key", "eventKey", "eventType");
        if (!StringUtils.hasText(type)) {
            return StringUtils.hasText(first(node, "message_id", "messageId", "msgId"));
        }
        String lower = type.toLowerCase();
        return lower.contains("recall") || type.contains("撤回");
    }

    private static JsonNode parse(String line) {
        if (!StringUtils.hasText(line)) {
            return null;
        }
        String raw = line.trim();
        if (!raw.startsWith("{")) {
            return null;
        }
        try {
            return JSON.readTree(raw);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String first(JsonNode node, String... names) {
        for (String name : names) {
            JsonNode value = node.get(name);
            if (value != null && value.isTextual() && StringUtils.hasText(value.asText())) {
                return value.asText().trim();
            }
        }
        return "";
    }

    private void enrich(ProcessBuilder builder) {
        Map<String, String> env = builder.environment();
        String home = firstNonBlank(properties.getChatPullHome(), System.getProperty("user.home"),
                System.getenv("HOME"), System.getenv("USERPROFILE"));
        if (StringUtils.hasText(home)) {
            env.put("HOME", home);
            env.put("USERPROFILE", home);
        }
        if (StringUtils.hasText(properties.getChatPullProfile())) {
            builder.command().add("--profile");
            builder.command().add(properties.getChatPullProfile().trim());
        }
    }

    private static boolean commandExists(String command) {
        if (command.contains("/") || command.contains("\\")) {
            return Files.isRegularFile(Path.of(command));
        }
        return true;
    }

    private static String trim(String line) {
        String text = line == null ? "" : line.trim().replaceAll("\\s+", " ");
        return text.length() > 240 ? text.substring(0, 240) : text;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return "";
    }
}
