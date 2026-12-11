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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.TimeUnit;

/**
 * 主动读取群聊天记录（不依赖 @）。
 * <p>钉钉 Stream 只推送 @ 机器人的消息；普通粘贴订单不会进回调。
 * 通过钉钉开放接口（应用 accessToken + 群 openConversationId）按时间窗拉取群消息。
 * <p>只保留正常员工消息；机器人/系统消息丢弃；同一客户以最后一条订单消息为准。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderGroupChatPullService {

    private static final DateTimeFormatter DWS_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern MOBILE = Pattern.compile("(1\\d{10})");
    private static final Pattern SENDER_MOBILE = Pattern.compile("发件人\\s*[:：]\\s*.*?(\\d{11})");
    private static final Pattern MEMBER_MOBILE = Pattern.compile("积分到\\s*[:：]\\s*.*?(\\d{11})");
    private static final Pattern RECEIVER_MOBILE = Pattern.compile("收件人\\s*\\d*\\s*[:：]\\s*.*?(\\d{11})");

    private final OrderImportProperties properties;
    private final OrderTextParser textParser;
    private final ObjectMapper objectMapper;
    private final OrderDwsInstaller dwsInstaller;
    private final OrderDingTalkChatClient dingTalkChatClient;
    private final OrderGroupMessageStore groupMessageStore;
    private final OrderGroupFilePullService groupFilePullService;

    public record PullResult(List<String> orderTexts, String note, boolean ok) {
    }

    /** 内部：带发送者与时间的消息，便于过滤与客户去重。 */
    record ChatMsg(
            String text,
            String senderId,
            String senderNick,
            String senderType,
            long createTimeMs,
            boolean botLike
    ) {
    }

    public PullResult pullOrderTexts(String openConversationId, LocalDateTime windowStart) {
        if (!properties.isChatPullEnabled()) {
            return new PullResult(List.of(), "已关闭主动拉群消息（robot.order-import.chat-pull-enabled=false）", false);
        }
        if (!StringUtils.hasText(openConversationId) || windowStart == null) {
            return new PullResult(List.of(), "缺少群 ID 或窗口起点", false);
        }

        try {
            log.info("pull group chat via dingtalk api cid={} start={}", openConversationId, windowStart);
            List<String> texts = new ArrayList<>();
            String apiError = "";
            boolean apiOk = false;
            if (dingTalkChatClient != null) {
                OrderDingTalkChatClient.ListResult listed = dingTalkChatClient.listGroupMessages(
                        openConversationId.trim(), windowStart);
                apiOk = listed.ok();
                if (listed.ok()) {
                    texts.addAll(extractOrderTexts(listed.json()));
                } else {
                    apiError = listed.error() == null ? "" : listed.error();
                    log.warn("dingtalk list group messages cid={}: {}", openConversationId, apiError);
                }
            }
            if (groupMessageStore != null) {
                texts.addAll(extractOrderTexts(groupMessageStore.loadWindowJson(
                        openConversationId.trim(), windowStart)));
            }
            String fileNote = "";
            boolean fileOk = true;
            if (groupFilePullService != null) {
                OrderGroupFilePullService.FilePull files = groupFilePullService.pullWindowFiles(
                        openConversationId.trim(), windowStart);
                fileOk = files.ok();
                fileNote = files.note() == null ? "" : files.note();
                if (files.orderTexts() != null) {
                    for (String text : files.orderTexts()) {
                        if (usableOrderText(text)) {
                            texts.add(text.trim());
                        }
                    }
                }
            }
            // 窗口内全部订单和修改消息都保留，去重与覆盖在汇总时按收件人处理。
            boolean missingApi = apiError.toLowerCase().contains("api is not found")
                    || apiError.toLowerCase().contains("not found");
            if (!apiOk && !missingApi && texts.isEmpty() && StringUtils.hasText(apiError) && !StringUtils.hasText(fileNote)) {
                return new PullResult(List.of(), apiError, false);
            }
            if (texts.isEmpty() && !fileOk && StringUtils.hasText(fileNote)
                    && !fileNote.toLowerCase().contains("convfile.space.read")) {
                return new PullResult(List.of(), fileNote, false);
            }
            String note = "已通过钉钉接口读取员工订单 " + texts.size() + " 段（仅正常员工；窗口内全部保留）";
            if (fileOk && StringUtils.hasText(fileNote)) {
                note = note + "；" + fileNote;
            }
            return new PullResult(texts, note, true);
        } catch (Exception ex) {
            log.warn("pull group chat failed cid={}: {}", openConversationId, ex.getMessage());
            return new PullResult(List.of(), "钉钉拉取群消息异常：" + ex.getMessage(), false);
        }
    }

    private static List<String> keepLastTextPerCustomer(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        Map<String, String> last = new LinkedHashMap<>();
        for (String text : texts) {
            if (StringUtils.hasText(text)) {
                last.put(customerKey(text), text);
            }
        }
        return new ArrayList<>(last.values());
    }

    /** 解析 dws 可执行文件：配置项 → 自动探测常见路径 → PATH 中的 dws。 */
    String resolveDwsExecutable() {
        String configured = properties.getChatPullCommand();
        if (StringUtils.hasText(configured) && !"dws".equalsIgnoreCase(configured.trim())
                && !"auto".equalsIgnoreCase(configured.trim())) {
            Path p = Path.of(configured.trim());
            if (Files.isRegularFile(p) && Files.isExecutable(p)) {
                return p.toAbsolutePath().toString();
            }
            if (Files.isRegularFile(p)) {
                return p.toAbsolutePath().toString();
            }
            log.warn("configured chat-pull-command not found: {}", configured);
        }

        for (Path candidate : candidatePaths()) {
            try {
                if (Files.isRegularFile(candidate)) {
                    return candidate.toAbsolutePath().normalize().toString();
                }
            } catch (Exception ignored) {
                // continue
            }
        }

        if (dwsInstaller != null) {
            String installed = dwsInstaller.ensureInstalled();
            if (StringUtils.hasText(installed)) {
                return installed;
            }
        }

        if (!StringUtils.hasText(configured) || "dws".equalsIgnoreCase(configured.trim())
                || "auto".equalsIgnoreCase(configured.trim())) {
            return "dws";
        }
        // 配置路径不存在时不要把缺失路径交给 ProcessBuilder，否则会报 No such file or directory
        return "";
    }

    private static boolean looksLikePath(String value) {
        return value.contains("/") || value.contains("\\") || value.endsWith(".exe");
    }

    private List<Path> candidatePaths() {
        List<Path> list = new ArrayList<>();
        String home = firstNonBlank(properties.getChatPullHome(), System.getProperty("user.home"),
                System.getenv("HOME"), System.getenv("USERPROFILE"));
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

        list.add(Path.of("/opt/xby-admin/bin/dws"));
        list.add(Path.of("/usr/local/bin/dws"));

        if (StringUtils.hasText(home)) {
            Path h = Path.of(home);
            list.add(h.resolve(".local/bin/dws"));
            if (windows) {
                list.add(h.resolve(".qwenworkcn/bin/ext/dws-core-windows-amd64.exe"));
                list.add(h.resolve(".qwenworkcn/bin/dws.cmd"));
                list.add(h.resolve("AppData/Local/Programs/dws/dws.exe"));
            } else {
                list.add(h.resolve(".qwenworkcn/bin/ext/dws-core-linux-amd64"));
                list.add(h.resolve(".qwenworkcn/bin/linux/dws"));
            }
        }
        String userprofile = System.getenv("USERPROFILE");
        if (StringUtils.hasText(userprofile)) {
            list.add(Path.of(userprofile, ".qwenworkcn", "bin", "ext", "dws-core-windows-amd64.exe"));
        }
        return list;
    }

    private void enrichEnvironment(ProcessBuilder pb) {
        Map<String, String> env = pb.environment();
        String home = firstNonBlank(properties.getChatPullHome(), System.getProperty("user.home"),
                System.getenv("HOME"), System.getenv("USERPROFILE"));
        if (StringUtils.hasText(home)) {
            env.put("HOME", home);
            env.put("USERPROFILE", home);
        }
        String path = env.getOrDefault("PATH", env.getOrDefault("Path", ""));
        StringBuilder prepend = new StringBuilder();
        for (Path dir : List.of(
                Path.of("/opt/xby-admin/bin"),
                Path.of("/usr/local/bin"),
                StringUtils.hasText(home) ? Path.of(home, ".local", "bin") : null,
                StringUtils.hasText(home) ? Path.of(home, ".qwenworkcn", "bin", "ext") : null
        )) {
            if (dir != null && Files.isDirectory(dir)) {
                prepend.append(dir.toAbsolutePath()).append(java.io.File.pathSeparator);
            }
        }
        if (!prepend.isEmpty()) {
            env.put("PATH", prepend + path);
            env.put("Path", prepend + path);
        }
    }

    List<String> extractOrderTexts(String jsonOrText) {
        List<ChatMsg> msgs = extractChatMessages(jsonOrText);
        List<ChatMsg> staffOrders = new ArrayList<>();
        for (ChatMsg msg : msgs) {
            if (msg.botLike()) {
                continue;
            }
            if (!isStaffSender(msg)) {
                continue;
            }
            if (!StringUtils.hasText(msg.text())
                    || (!usableOrderText(msg.text()) && !OrderWindowMerger.looksLikeCorrection(msg.text())
                    && !OrderWindowMerger.isCorrectionMessage(msg.text()))) {
                continue;
            }
            staffOrders.add(msg);
        }
        List<String> texts = new ArrayList<>();
        for (ChatMsg msg : staffOrders) {
            texts.add(msg.text());
        }
        return texts;
    }

    /** 解析 dws JSON → 消息列表（供测试）。 */
    List<ChatMsg> extractChatMessages(String jsonOrText) {
        List<ChatMsg> out = new ArrayList<>();
        if (!StringUtils.hasText(jsonOrText)) {
            return out;
        }
        String raw = jsonOrText.trim();
        try {
            JsonNode root = objectMapper.readTree(raw);
            collectMessages(root, out);
        } catch (Exception parseEx) {
            int start = raw.indexOf('{');
            int end = raw.lastIndexOf('}');
            if (start >= 0 && end > start) {
                try {
                    JsonNode root = objectMapper.readTree(raw.substring(start, end + 1));
                    collectMessages(root, out);
                } catch (Exception ignored) {
                    maybeAddRaw(out, raw);
                }
            } else {
                maybeAddRaw(out, raw);
            }
        }
        out.sort(Comparator.comparingLong(ChatMsg::createTimeMs));
        return out;
    }

    private void collectMessages(JsonNode node, List<ChatMsg> out) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                collectMessages(child, out);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        JsonNode messages = firstArray(node, "messages", "items", "list", "data", "result");
        if (messages != null && messages.size() > 0) {
            for (JsonNode msg : messages) {
                ChatMsg parsed = toChatMsg(msg);
                if (parsed != null) {
                    out.add(parsed);
                }
            }
            return;
        }
        ChatMsg single = toChatMsg(node);
        if (single != null && StringUtils.hasText(single.text())) {
            out.add(single);
        }
        if (node.has("data")) {
            collectMessages(node.get("data"), out);
        }
        if (node.has("result") && (messages == null)) {
            collectMessages(node.get("result"), out);
        }
    }

    private ChatMsg toChatMsg(JsonNode msg) {
        if (msg == null || !msg.isObject()) {
            return null;
        }
        String text = messageText(msg);
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String cleaned = text.replace('\u00A0', ' ').trim();
        if (!cleaned.contains("\n") && cleaned.contains("\\n")) {
            cleaned = cleaned.replace("\\n", "\n");
        }
        String senderId = firstText(msg, "senderId", "senderStaffId", "staffId", "openDingTalkId", "senderOpenId");
        String senderNick = firstText(msg, "senderNick", "senderName", "nick", "name", "creatorNick");
        String senderType = firstText(msg, "senderType", "sender_type", "userType", "msgUserType", "type");
        long createMs = readTimeMs(msg);
        boolean bot = looksLikeBot(msg, senderNick, senderType, cleaned);
        return new ChatMsg(cleaned, senderId, senderNick, senderType, createMs, bot);
    }

    private static boolean looksLikeBot(JsonNode msg, String senderNick, String senderType, String text) {
        String type = senderType == null ? "" : senderType.toLowerCase(Locale.ROOT);
        if (type.contains("bot") || type.contains("robot") || type.contains("system")
                || "assistant".equals(type)) {
            return true;
        }
        if (msg.has("robotCode") && StringUtils.hasText(msg.path("robotCode").asText())) {
            return true;
        }
        if (msg.path("isBot").asBoolean(false) || msg.path("bot").asBoolean(false)) {
            return true;
        }
        String nick = senderNick == null ? "" : senderNick;
        if (nick.contains("小灵通") || nick.contains("机器人") || nick.contains("钉钉助手")
                || nick.equalsIgnoreCase("bot") || nick.contains("Webhook")) {
            return true;
        }
        // 机器人回帖特征
        if (text.startsWith("### 生成发货单") || text.startsWith("### 导入 ERP")
                || text.contains("已从群聊拉取") || text.contains("确认导入ERP")
                || text.contains("出表请 @我")) {
            return true;
        }
        return false;
    }

    /**
     * 正常员工：非 bot；有员工 senderId/staff 字段，或至少不是明显外部/匿名 bot。
     * dws 字段不全时：只要不是 botLike 且正文像订单，即视为员工粘贴。
     */
    static boolean isStaffSender(ChatMsg msg) {
        if (msg == null || msg.botLike()) {
            return false;
        }
        String type = msg.senderType() == null ? "" : msg.senderType().toLowerCase(Locale.ROOT);
        if (type.contains("bot") || type.contains("robot") || type.contains("system")) {
            return false;
        }
        // dws 的 type 经常是消息类型（text/markdown），不是发送者身份；非机器人即视为员工消息
        return true;
    }

    /**
     * 同一客户只保留时间上最后一条订单消息。
     * 客户键：积分手机 → 发件人手机 → 首个收件人手机 → 全文哈希兜底。
     */
    List<String> dedupeByCustomerLast(List<ChatMsg> staffOrders) {
        if (staffOrders == null || staffOrders.isEmpty()) {
            return List.of();
        }
        List<ChatMsg> sorted = new ArrayList<>(staffOrders);
        sorted.sort(Comparator.comparingLong(ChatMsg::createTimeMs));
        Map<String, ChatMsg> byCustomer = new LinkedHashMap<>();
        for (ChatMsg msg : sorted) {
            String key = customerKey(msg.text());
            byCustomer.put(key, msg);
        }
        List<ChatMsg> kept = new ArrayList<>(byCustomer.values());
        kept.sort(Comparator.comparingLong(ChatMsg::createTimeMs));
        List<String> texts = new ArrayList<>();
        for (ChatMsg msg : kept) {
            texts.add(msg.text());
        }
        return texts;
    }

    static String customerKey(String text) {
        if (!StringUtils.hasText(text)) {
            return "empty";
        }
        Matcher m = MEMBER_MOBILE.matcher(text);
        if (m.find()) {
            return "m:" + m.group(1);
        }
        m = SENDER_MOBILE.matcher(text);
        if (m.find()) {
            return "s:" + m.group(1);
        }
        m = RECEIVER_MOBILE.matcher(text);
        if (m.find()) {
            return "r:" + m.group(1);
        }
        m = MOBILE.matcher(text);
        if (m.find()) {
            return "p:" + m.group(1);
        }
        return "t:" + Integer.toHexString(text.replaceAll("\\s+", "").hashCode());
    }

    private boolean usableOrderText(String text) {
        return textParser.looksLikeOrderText(text)
                || (text != null && text.contains("收件人") && text.contains("地址"));
    }

    private void maybeAddRaw(List<ChatMsg> out, String raw) {
        if (StringUtils.hasText(raw) && usableOrderText(raw)) {
            out.add(new ChatMsg(raw.trim(), "", "", "user", 0L, false));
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

    private String messageText(JsonNode msg) {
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
                String rawText = n.asText().trim();
                if (rawText.startsWith("{") || rawText.startsWith("[")) {
                    String nested = nestedText(rawText);
                    if (StringUtils.hasText(nested)) {
                        return nested;
                    }
                }
                return rawText;
            }
            if (n.isObject()) {
                String nested = nestedFromObject(n);
                if (StringUtils.hasText(nested)) {
                    return nested;
                }
            }
            if (n.isArray()) {
                StringBuilder sb = new StringBuilder();
                for (JsonNode part : n) {
                    if (part.isTextual()) {
                        sb.append(part.asText());
                    } else if (part.isObject()) {
                        String nested = nestedFromObject(part);
                        if (StringUtils.hasText(nested)) {
                            sb.append(nested);
                        }
                    }
                }
                if (!sb.isEmpty()) {
                    return sb.toString();
                }
            }
        }
        return "";
    }

    private String nestedText(String rawJson) {
        try {
            JsonNode node = objectMapper.readTree(rawJson);
            if (node.isObject()) {
                return nestedFromObject(node);
            }
            if (node.isArray()) {
                StringBuilder sb = new StringBuilder();
                for (JsonNode part : node) {
                    if (part.isTextual()) {
                        sb.append(part.asText());
                    } else if (part.isObject()) {
                        String nested = nestedFromObject(part);
                        if (StringUtils.hasText(nested)) {
                            sb.append(nested);
                        }
                    }
                }
                return sb.toString();
            }
        } catch (Exception ignored) {
            return "";
        }
        return "";
    }

    private static String nestedFromObject(JsonNode n) {
        if (n == null || !n.isObject()) {
            return "";
        }
        for (String key : new String[]{"content", "text", "markdown", "body"}) {
            JsonNode c = n.get(key);
            if (c != null && c.isTextual() && StringUtils.hasText(c.asText())) {
                return c.asText();
            }
        }
        return "";
    }

    private static String firstText(JsonNode msg, String... keys) {
        for (String key : keys) {
            JsonNode n = msg.get(key);
            if (n != null && n.isTextual() && StringUtils.hasText(n.asText())) {
                return n.asText().trim();
            }
            if (n != null && n.isNumber()) {
                return n.asText();
            }
        }
        return "";
    }

    private static long readTimeMs(JsonNode msg) {
        String[] keys = {"createTime", "createAt", "createdAt", "sendTime", "time", "msgCreateTime"};
        for (String key : keys) {
            JsonNode n = msg.get(key);
            if (n == null || n.isNull()) {
                continue;
            }
            if (n.isNumber()) {
                long v = n.asLong();
                return v < 1_000_000_000_000L ? v * 1000L : v;
            }
            if (n.isTextual()) {
                String s = n.asText().trim();
                if (s.matches("\\d+")) {
                    long v = Long.parseLong(s);
                    return v < 1_000_000_000_000L ? v * 1000L : v;
                }
                try {
                    return LocalDateTime.parse(s.replace('T', ' ').substring(0, Math.min(19, s.length())),
                            DWS_TIME).atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
                } catch (Exception ignored) {
                    // continue
                }
            }
        }
        return 0L;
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

    private static String shortName(String path) {
        if (!StringUtils.hasText(path)) {
            return path;
        }
        int i = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return i >= 0 ? path.substring(i + 1) : path;
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) {
            return "";
        }
        for (String v : vals) {
            if (StringUtils.hasText(v)) {
                return v.trim();
            }
        }
        return "";
    }
}
