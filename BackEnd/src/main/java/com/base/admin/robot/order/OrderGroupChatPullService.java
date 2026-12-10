package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 主动读取群聊天记录（不依赖 @）。
 * <p>钉钉 Stream 只推送 @ 机器人的消息；普通粘贴订单不会进回调。
 * 这里通过本机已登录的 {@code dws chat message list} 按时间窗拉取群消息。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderGroupChatPullService {

    private static final DateTimeFormatter DWS_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final OrderImportProperties properties;
    private final OrderTextParser textParser;
    private final ObjectMapper objectMapper;

    public record PullResult(List<String> orderTexts, String note, boolean ok) {
    }

    public PullResult pullOrderTexts(String openConversationId, LocalDateTime windowStart) {
        if (!properties.isChatPullEnabled()) {
            return new PullResult(List.of(), "已关闭主动拉群消息（robot.order-import.chat-pull-enabled=false）", false);
        }
        if (!StringUtils.hasText(openConversationId) || windowStart == null) {
            return new PullResult(List.of(), "缺少群 ID 或窗口起点", false);
        }
        String cmd = StringUtils.hasText(properties.getChatPullCommand())
                ? properties.getChatPullCommand().trim() : "dws";
        List<String> args = new ArrayList<>();
        args.add(cmd);
        if (StringUtils.hasText(properties.getChatPullProfile())) {
            args.add("--profile");
            args.add(properties.getChatPullProfile().trim());
        }
        args.add("chat");
        args.add("message");
        args.add("list");
        args.add("--group");
        args.add(openConversationId.trim());
        args.add("--time");
        args.add(windowStart.format(DWS_TIME));
        args.add("--direction");
        args.add("newer");
        args.add("--page-all");
        args.add("--page-limit");
        args.add(String.valueOf(Math.max(1, properties.getChatPullPageLimit())));
        args.add("--no-reactions");
        args.add("--format");
        args.add("json");

        try {
            ProcessBuilder pb = new ProcessBuilder(args);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String output;
            try (InputStream in = p.getInputStream()) {
                output = readFully(in);
            }
            int timeout = Math.max(15, properties.getChatPullTimeoutSeconds());
            boolean finished = p.waitFor(timeout, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return new PullResult(List.of(), "拉群消息超时（" + timeout + "s）", false);
            }
            int code = p.exitValue();
            if (code != 0) {
                String hint = truncate(output, 400);
                log.warn("dws chat message list exit={} cid={} out={}", code, openConversationId, hint);
                return new PullResult(List.of(), "拉群消息失败(exit=" + code + ")：" + hint
                        + "。请确认服务器已安装并登录 dws，且该账号在目标群内。", false);
            }
            List<String> texts = extractOrderTexts(output);
            return new PullResult(texts, "已从群聊拉取 " + texts.size() + " 段订单文本", true);
        } catch (Exception ex) {
            log.warn("pull group chat failed cid={}: {}", openConversationId, ex.getMessage());
            return new PullResult(List.of(), "拉群消息异常：" + ex.getMessage()
                    + "。请确认 PATH 中有 dws，或配置 robot.order-import.chat-pull-command。", false);
        }
    }

    List<String> extractOrderTexts(String jsonOrText) {
        Set<String> texts = new LinkedHashSet<>();
        if (!StringUtils.hasText(jsonOrText)) {
            return List.of();
        }
        String raw = jsonOrText.trim();
        try {
            JsonNode root = objectMapper.readTree(raw);
            collectFromNode(root, texts);
        } catch (Exception parseEx) {
            // 非纯 JSON：尝试从混合输出里截取首个 { ... }
            int start = raw.indexOf('{');
            int end = raw.lastIndexOf('}');
            if (start >= 0 && end > start) {
                try {
                    JsonNode root = objectMapper.readTree(raw.substring(start, end + 1));
                    collectFromNode(root, texts);
                } catch (Exception ignored) {
                    maybeAddOrder(texts, raw);
                }
            } else {
                maybeAddOrder(texts, raw);
            }
        }
        return new ArrayList<>(texts);
    }

    private void collectFromNode(JsonNode node, Set<String> texts) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                collectFromNode(child, texts);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        JsonNode messages = firstArray(node, "messages", "items", "list", "data");
        if (messages != null) {
            for (JsonNode msg : messages) {
                String text = messageText(msg);
                maybeAddOrder(texts, text);
            }
            return;
        }
        // 单条消息对象
        String text = messageText(node);
        if (StringUtils.hasText(text)) {
            maybeAddOrder(texts, text);
        }
        // 嵌套 data
        if (node.has("data")) {
            collectFromNode(node.get("data"), texts);
        }
        if (node.has("result")) {
            collectFromNode(node.get("result"), texts);
        }
    }

    private static JsonNode firstArray(JsonNode node, String... names) {
        for (String name : names) {
            JsonNode n = node.get(name);
            if (n != null && n.isArray()) {
                return n;
            }
            if (n != null && n.isObject()) {
                JsonNode nested = firstArray(n, "messages", "items", "list");
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    private static String messageText(JsonNode msg) {
        if (msg == null || !msg.isObject()) {
            return "";
        }
        String[] keys = {"text", "content", "body", "markdown", "msgContent", "messageContent"};
        for (String key : keys) {
            JsonNode n = msg.get(key);
            if (n == null || n.isNull()) {
                continue;
            }
            if (n.isTextual() && StringUtils.hasText(n.asText())) {
                return n.asText();
            }
            if (n.isObject()) {
                JsonNode c = n.get("content");
                if (c != null && c.isTextual()) {
                    return c.asText();
                }
                JsonNode t = n.get("text");
                if (t != null && t.isTextual()) {
                    return t.asText();
                }
            }
        }
        return "";
    }

    private void maybeAddOrder(Set<String> texts, String text) {
        if (!StringUtils.hasText(text)) {
            return;
        }
        String cleaned = text.replace('\u00A0', ' ').trim();
        if (textParser.looksLikeOrderText(cleaned)) {
            texts.add(cleaned);
        }
    }

    private static String readFully(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }
}
