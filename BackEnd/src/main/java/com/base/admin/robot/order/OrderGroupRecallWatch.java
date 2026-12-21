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
    private final OrderDwsAuthService authService;
    private final OrderGroupProfileSync profileSync;

    private final Map<String, Process> running = new ConcurrentHashMap<>();
    private final Map<String, Boolean> ready = new ConcurrentHashMap<>();
    private final Map<String, Long> startedAt = new ConcurrentHashMap<>();
    private final Map<String, FailState> fails = new ConcurrentHashMap<>();
    private volatile boolean authDown;

    record FailState(int count, long nextRetryAt) {
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 20_000)
    public void reconcile() {
        if (!properties.isChatPullEnabled()) {
            return;
        }
        String dws = chatPullService.resolveDwsExecutable();
        if (!StringUtils.hasText(dws) || ("dws".equals(dws) && !commandExists(dws))) {
            return;
        }
        if (!authService.check().authenticated()) {
            authDown = true;
            return;
        }
        if (authDown) {
            fails.clear();
            authDown = false;
        }
        profileSync.ensureKnownGroups();
        List<String> groups;
        try {
            groups = jdbc.query("""
                    SELECT open_conversation_id FROM robot_group_profile
                     WHERE is_active = 1 AND enabled = 1
                       AND (title LIKE '%下单%'
                            OR title IN ('玛挪亚下单群', '沙番下单群', '企得宝机器人导单测试-下单'))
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
            if (!dueForRetry(id, System.currentTimeMillis())) {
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
        ready.clear();
        startedAt.clear();
        fails.clear();
    }

    /** 给王方扬看的订阅状态。登录失效时三个群都还没订上。 */
    public String watchState(String title, boolean authenticated) {
        if (!authenticated) {
            return "未订阅";
        }
        String cid = conversationIdOf(title);
        if (!StringUtils.hasText(cid)) {
            return "还没登记到这个群";
        }
        Process process = running.get(cid);
        if (process != null && process.isAlive() && Boolean.TRUE.equals(ready.get(cid))) {
            return "已订阅";
        }
        if (process != null && process.isAlive()) {
            return "正在连接";
        }
        FailState fail = fails.get(cid);
        if (fail != null && System.currentTimeMillis() < fail.nextRetryAt()) {
            return "订阅失败，稍后重试";
        }
        return "未订阅";
    }

    private String conversationIdOf(String title) {
        if (!StringUtils.hasText(title)) {
            return "";
        }
        try {
            List<String> ids = jdbc.query("""
                    SELECT open_conversation_id FROM robot_group_profile
                     WHERE is_active = 1 AND enabled = 1 AND title = ?
                     LIMIT 1
                    """, (rs, i) -> rs.getString(1), title.trim());
            return ids.isEmpty() || ids.get(0) == null ? "" : ids.get(0).trim();
        } catch (Exception ex) {
            return "";
        }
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
            startedAt.put(conversationId, System.currentTimeMillis());
            log.info("watching group message recall cid={}", conversationId);
            Thread thread = new Thread(() -> read(conversationId, process), "order-recall-" + conversationId.hashCode());
            thread.setDaemon(true);
            thread.start();
        } catch (Exception ex) {
            rememberFailure(conversationId, false, 0L);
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
                    if (line.contains("ready")) {
                        ready.put(conversationId, Boolean.TRUE);
                    }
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
            boolean wasReady = Boolean.TRUE.equals(ready.get(conversationId));
            Long started = startedAt.get(conversationId);
            long livedMs = started == null ? 0L : Math.max(0L, System.currentTimeMillis() - started);
            running.remove(conversationId, process);
            ready.remove(conversationId);
            startedAt.remove(conversationId);
            rememberFailure(conversationId, wasReady, livedMs);
            if (process.isAlive()) {
                process.destroy();
            }
        }
    }

    boolean dueForRetry(String conversationId, long now) {
        FailState fail = fails.get(conversationId);
        return fail == null || now >= fail.nextRetryAt();
    }

    void rememberFailure(String conversationId, boolean wasReady, long livedMs) {
        if (!StringUtils.hasText(conversationId)) {
            return;
        }
        if (stable(wasReady, livedMs)) {
            fails.remove(conversationId);
            return;
        }
        int count = 1;
        FailState previous = fails.get(conversationId);
        if (previous != null) {
            count = previous.count() + 1;
        }
        long delay = backoffMs(count);
        fails.put(conversationId, new FailState(count, System.currentTimeMillis() + delay));
        log.warn("group recall watch stopped cid={} ready={} livedMs={} retryInMs={}",
                conversationId, wasReady, livedMs, delay);
    }

    static boolean stable(boolean wasReady, long livedMs) {
        return wasReady && livedMs >= 120_000L;
    }

    static long backoffMs(int count) {
        if (count <= 1) {
            return 120_000L;
        }
        if (count == 2) {
            return 300_000L;
        }
        if (count == 3) {
            return 900_000L;
        }
        return 1_800_000L;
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
