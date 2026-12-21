package com.base.admin.robot.order;

import com.base.admin.config.DingTalkProperties;
import com.base.admin.service.AiChatService;
import com.base.admin.service.DingTalkAppService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.DataFormatException;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;

/**
 * 定期汇总时读取群文件空间：群里发出的文件会落到群文件，不依赖机器人回调。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderGroupFilePullService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final int MAX_FILES = 40;
    private static final int MAX_BYTES = 10 * 1024 * 1024;

    private final DingTalkAppService dingTalkAppService;
    private final DingTalkProperties dingTalkProperties;
    private final OrderShipRobotService shipRobotService;
    private final OrderErpRobotService erpRobotService;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;
    private final OrderFileContentParser fileParser;
    private final AiChatService aiChatService;
    private final OrderImportProperties properties;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** 签名下载自己跟跳转。钉钉 OSS 走 HTTP/1.1，HTTP/2 会把同一条签名下载成另一份内容。 */
    private static final HttpClient SIGNED_HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();
    private final Map<String, String> unionIdCache = new ConcurrentHashMap<>();

    private record CachedToken(String token, Instant expireAt) {
        boolean alive() {
            return StringUtils.hasText(token) && expireAt != null && Instant.now().isBefore(expireAt);
        }
    }

    /**
     * 签名头跟哪一跳走。
     * 直链有时自己带查询签名，多带的 Authorization 会让 OSS 返回加密原文；
     * 跨主机 302 之后继续带签名头，也会把下一跳打成另一份内容。
     */
    enum SignatureRelay {
        ALL_HOPS, FIRST_HOST, NONE
    }

    public record FilePull(List<String> orderTexts, String note, boolean ok) {
    }

    public record LatestErpFiles(byte[] boutique, byte[] cold) {
    }

    /**
     * 读取群文件里最新的 ERP 精品 / 冷鲜导入表，便于核对后改过的表格按修改内容导入。
     * 没有权限或没有这类文件时返回空内容，调用方改用生成时保存的表格。
     */
    public LatestErpFiles latestErpFiles(String openConversationId, LocalDateTime generatedAt) {
        if (!StringUtils.hasText(openConversationId)) {
            return new LatestErpFiles(null, null);
        }
        DingTalkAppService.Credential cred = xiaolingTongCredential();
        if (cred == null) {
            return new LatestErpFiles(null, null);
        }
        try {
            String token = accessToken(cred);
            LocalDateTime start = generatedAt == null ? LocalDateTime.now().minusDays(2) : generatedAt.minusMinutes(1);
            List<String> operators = operatorUnionIds(cred, openConversationId, start);
            String spaceId = "";
            String unionId = "";
            for (String candidate : operators) {
                SpaceQuery space = querySpace(token, candidate, openConversationId.trim());
                if (space.missingPermission()) {
                    return new LatestErpFiles(null, null);
                }
                if (space.ok()) {
                    spaceId = space.spaceId();
                    unionId = candidate;
                    break;
                }
            }
            if (!StringUtils.hasText(spaceId)) {
                return new LatestErpFiles(null, null);
            }
            GroupFile boutique = null;
            GroupFile cold = null;
            Instant since = start.atZone(SHANGHAI).toInstant();
            String next = "";
            for (int page = 0; page < Math.max(1, properties.getChatPullPageLimit()); page++) {
                ObjectNode body = objectMapper.createObjectNode();
                ObjectNode option = body.putObject("option");
                option.put("maxResults", 50);
                option.put("order", "DESC");
                if (StringUtils.hasText(next)) {
                    option.put("nextToken", next);
                }
                JsonNode json = post(token,
                        "https://api.dingtalk.com/v1.0/storage/spaces/" + enc(spaceId)
                                + "/dentries/listAll?unionId=" + enc(unionId),
                        body);
                JsonNode dentries = json.path("dentries");
                if (dentries.isArray()) {
                    for (JsonNode item : dentries) {
                        if (!"FILE".equalsIgnoreCase(item.path("type").asText())) {
                            continue;
                        }
                        String name = item.path("name").asText("");
                        Instant modified = parseTime(item.path("modifiedTime").asText(item.path("createTime").asText("")));
                        if (modified != null && modified.isBefore(since)) {
                            continue;
                        }
                        GroupFile file = new GroupFile(item.path("id").asText(""), name,
                                item.path("modifiedTime").asText(""), item.path("size").asLong(0), creatorOf(item));
                        if (isBoutiqueErpName(name) && boutique == null) {
                            boutique = file;
                        } else if (isColdErpName(name) && cold == null) {
                            cold = file;
                        }
                    }
                }
                next = json.path("nextToken").asText("");
                if (!StringUtils.hasText(next) || (boutique != null && cold != null)) {
                    break;
                }
            }
            byte[] boutiqueBytes = boutique == null ? null : download(token, spaceId, unionId, boutique);
            byte[] coldBytes = cold == null ? null : download(token, spaceId, unionId, cold);
            return new LatestErpFiles(boutiqueBytes, coldBytes);
        } catch (Exception ex) {
            log.info("latest erp files skipped cid={}: {}", openConversationId, ex.getMessage());
            return new LatestErpFiles(null, null);
        }
    }

    static boolean isBoutiqueErpName(String name) {
        if (!StringUtils.hasText(name)) {
            return false;
        }
        String n = name.trim();
        return n.startsWith("ERP精品导入-") || n.contains("精品门店订单导入");
    }

    static boolean isColdErpName(String name) {
        if (!StringUtils.hasText(name)) {
            return false;
        }
        String n = name.trim();
        return n.startsWith("ERP冷鲜顺丰导入-") || n.contains("冷鲜顺丰导入");
    }

    public FilePull pullWindowFiles(String openConversationId, LocalDateTime windowStart) {
        // 下单群订单只从已收录的 @ 消息出表，不再拉群文件、不再申请 downloadInfos。
        return new FilePull(List.of(), "", true);
    }

    private FilePull pullWindowFilesUnused(String openConversationId, LocalDateTime windowStart) {
        if (!StringUtils.hasText(openConversationId) || windowStart == null) {
            return new FilePull(List.of(), "", true);
        }
        DingTalkAppService.Credential cred = xiaolingTongCredential();
        if (cred == null) {
            return new FilePull(List.of(),
                    "读不到下单群发货单：群文件只用小灵通的权限，小灵通应用未配置。ERP 订单助手不在群里，不能用它的凭证。",
                    false);
        }
        try {
            String token = accessToken(cred);
            List<String> operators = operatorUnionIds(cred, openConversationId, windowStart);
            if (operators.isEmpty()) {
                return new FilePull(List.of(), "没有可用于读取群文件的成员 unionId", false);
            }
            String spaceId = "";
            String unionId = "";
            String lastError = "";
            boolean appDenied = false;
            for (String candidate : operators) {
                SpaceQuery space = querySpace(token, candidate, openConversationId.trim());
                if (space.missingPermission()) {
                    appDenied = true;
                    lastError = space.error();
                    break;
                }
                if (space.ok()) {
                    spaceId = space.spaceId();
                    unionId = candidate;
                    break;
                }
                lastError = space.error();
            }
            if (!StringUtils.hasText(spaceId)) {
                if (appDenied) {
                    log.info("group files denied on 小灵通 token cid={} {}", openConversationId, lastError);
                    return new FilePull(List.of(),
                            "小灵通应用读群文件被拒绝：" + lastError, false);
                }
                return new FilePull(List.of(), "读取群文件空间失败：" + lastError, false);
            }
            List<GroupFile> files = listWindowFiles(token, spaceId, unionId, windowStart);
            List<String> texts = new ArrayList<>();
            int parsed = 0;
            int failed = 0;
            for (GroupFile file : files) {
                try {
                    byte[] bytes = download(token, spaceId, unionId, file);
                    if (bytes == null || bytes.length == 0) {
                        failed++;
                        continue;
                    }
                    List<String> part = parseBytes(file.name(), bytes);
                    texts.addAll(part);
                    parsed++;
                } catch (Exception ex) {
                    failed++;
                    log.warn("parse group file failed name={}: {}", file.name(), ex.getMessage());
                }
            }
            String note = "群文件识别 " + parsed + " 个，解析出订单 " + texts.size() + " 段"
                    + (failed > 0 ? "，失败 " + failed + " 个" : "");
            log.info("group files cid={} space={} files={} texts={}", openConversationId, spaceId, files.size(), texts.size());
            return new FilePull(texts, note, true);
        } catch (Exception ex) {
            String msg = ex.getMessage() == null ? "" : ex.getMessage();
            String lower = msg.toLowerCase();
            if (lower.contains("convfile.space.read") || lower.contains("群文件空间读权限")) {
                log.info("group files denied on 小灵通 token cid={}", openConversationId);
                return new FilePull(List.of(), "小灵通应用未开通群文件读取权限，读不到下单群发货单", false);
            }
            log.warn("pull group files failed cid={}: {}", openConversationId, msg);
            return new FilePull(List.of(), "读取群文件异常：" + msg, false);
        }
    }

    private List<String> parseBytes(String fileName, byte[] bytes) {
        if (OrderFileContentParser.looksLikeImage(fileName, bytes)) {
            String recognized = aiChatService.transcribeOrderImage(
                    bytes, OrderFileContentParser.imageMime(fileName, bytes));
            List<String> texts = fileParser.parseRecognizedText(recognized);
            if (texts.isEmpty() && StringUtils.hasText(recognized)
                    && recognized.contains("收件人") && recognized.contains("地址")) {
                return List.of(recognized.trim());
            }
            return texts;
        }
        return fileParser.parseToOrderTexts(fileName, bytes);
    }

    private List<String> operatorUnionIds(DingTalkAppService.Credential cred, String conversationId,
                                          LocalDateTime windowStart) {
        Set<String> ids = new LinkedHashSet<>();
        try {
            List<String> staffIds = jdbc.query("""
                    SELECT staff_id FROM (
                        SELECT staff_id, MAX(create_time) AS last_at
                          FROM robot_order_group_msg
                         WHERE open_conversation_id = ? AND staff_id <> ''
                         GROUP BY staff_id
                         ORDER BY last_at DESC
                         LIMIT 20
                    ) senders
                    """, (rs, i) -> rs.getString(1), conversationId);
            String oldToken = oldAccessToken(cred);
            for (String staffId : staffIds) {
                String unionId = unionIdOf(oldToken, staffId);
                if (StringUtils.hasText(unionId)) {
                    ids.add(unionId);
                }
            }
        } catch (Exception ex) {
            log.debug("resolve sender unionId failed: {}", ex.getMessage());
        }
        try {
            List<String> logged = jdbc.query("""
                    SELECT staff_id FROM (
                        SELECT staff_id, MAX(create_time) AS last_at
                          FROM robot_message_log
                         WHERE open_conversation_id = ? AND direction = 'IN' AND staff_id <> ''
                         GROUP BY staff_id
                         ORDER BY last_at DESC
                         LIMIT 20
                    ) senders
                    """, (rs, i) -> rs.getString(1), conversationId);
            String oldToken = oldAccessToken(cred);
            for (String staffId : logged) {
                String unionId = unionIdOf(oldToken, staffId);
                if (StringUtils.hasText(unionId)) {
                    ids.add(unionId);
                }
            }
        } catch (Exception ex) {
            log.debug("resolve message-log unionId failed: {}", ex.getMessage());
        }
        if (StringUtils.hasText(properties.getGroupFileOperatorUnionId())) {
            ids.add(properties.getGroupFileOperatorUnionId().trim());
        }
        try {
            List<String> stored = jdbc.query("""
                    SELECT dingtalk_union_id FROM hr_user_dingtalk
                     WHERE is_active = 1 AND dingtalk_union_id IS NOT NULL AND dingtalk_union_id <> ''
                     LIMIT 30
                    """, (rs, i) -> rs.getString(1));
            ids.addAll(stored);
        } catch (Exception ex) {
            log.debug("load stored unionId failed: {}", ex.getMessage());
        }
        return new ArrayList<>(ids);
    }

    private record SpaceQuery(String spaceId, String error, boolean missingPermission) {
        boolean ok() {
            return StringUtils.hasText(spaceId);
        }
    }

    private SpaceQuery querySpace(String token, String unionId, String conversationId) throws Exception {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("openConversationId", conversationId);
        JsonNode json = post(token,
                "https://api.dingtalk.com/v1.0/convFile/conversations/spaces/query?unionId=" + enc(unionId),
                body);
        if (missingConvFilePermission(json)) {
            return new SpaceQuery("", brief(json), true);
        }
        String spaceId = json.path("space").path("spaceId").asText("");
        if (!StringUtils.hasText(spaceId)) {
            return new SpaceQuery("", brief(json), false);
        }
        return new SpaceQuery(spaceId, "", false);
    }

    /**
     * 只有访问凭证所属应用没开通 ConvFile.Space.Read 才算应用级拒绝。
     * 某个 unionId 不在群里要换下一个群成员，不能因此放弃整段读取。
     */
    static boolean missingConvFilePermission(JsonNode json) {
        if (json == null) {
            return false;
        }
        String text = (json.path("code").asText("") + " "
                + json.path("message").asText("") + " "
                + json.path("errmsg").asText("") + " "
                + json.toString()).toLowerCase();
        return text.contains("convfile.space.read") || text.contains("群文件空间读权限");
    }

    record GroupFile(String id, String name, String createTime, long size, String creatorId) {
    }

    public record CaughtFile(String fileId, String name, String orderText, long createAtMs) {
    }

    public record SenderPull(List<CaughtFile> files, String note) {
    }

    /** 创建者对不上时，仍收下这段时间内最新的群文件。先发文件再 @，中间常会隔一会儿。 */
    static final Duration SENDER_RECENT = Duration.ofHours(2);

    /**
     * 群里发文件无法 @。纯 @ 时补这个人刚发的群文件。
     * 创建者能对上就用对上的；群文件接口经常不带回创建者，就收下最近两小时里最新的文件。
     * 订单截图走 {@link #latestSenderImages}，不把表格一起补进来。
     */
    public SenderPull latestSenderImages(String openConversationId, String staffId, int limit) {
        return latestSenderFiles(openConversationId, staffId, limit, true);
    }

    public SenderPull latestSenderFiles(String openConversationId, String staffId, int limit) {
        return latestSenderFiles(openConversationId, staffId, limit, false);
    }

    private SenderPull latestSenderFiles(String openConversationId, String staffId, int limit, boolean imagesOnly) {
        int cap = Math.max(0, Math.min(limit, 2));
        if (cap == 0 || !StringUtils.hasText(openConversationId) || !StringUtils.hasText(staffId)) {
            return new SenderPull(List.of(), "");
        }
        DingTalkAppService.Credential cred = xiaolingTongCredential();
        if (cred == null) {
            return new SenderPull(List.of(), "小灵通应用未配置，读不到群文件。");
        }
        try {
            String token = accessToken(cred);
            String senderUnion = unionIdOf(oldAccessToken(cred), staffId.trim());
            LocalDateTime windowStart = LocalDateTime.now().minusHours(24);
            List<String> operators = senderFirst(senderUnion, operatorUnionIds(cred, openConversationId, windowStart));
            if (operators.isEmpty()) {
                log.info("bare @ file backfill skipped, no operator cid={} staff={}", openConversationId, staffId);
                return new SenderPull(List.of(), "没有可用于读取群文件的成员。");
            }
            String spaceId = "";
            String unionId = "";
            String lastError = "";
            for (String candidate : operators) {
                SpaceQuery space = querySpace(token, candidate, openConversationId.trim());
                if (space.missingPermission()) {
                    log.info("bare @ space denied cid={} {}", openConversationId, space.error());
                    return new SenderPull(List.of(), "小灵通应用未开通群文件读取权限，读不到刚发的文件。");
                }
                if (space.ok()) {
                    spaceId = space.spaceId();
                    unionId = candidate;
                    break;
                }
                lastError = space.error();
            }
            if (!StringUtils.hasText(spaceId)) {
                log.info("bare @ space empty cid={} staff={} err={}", openConversationId, staffId, lastError);
                return new SenderPull(List.of(), "读取群文件空间失败。");
            }
            List<GroupFile> listed = listRecentFiles(token, spaceId, unionId, windowStart);
            if (imagesOnly) {
                listed = listed.stream().filter(file -> senderImageCandidate(file.name())).toList();
            }
            Instant recentSince = Instant.now().minus(SENDER_RECENT);
            List<GroupFile> picked = pickSenderFiles(listed, senderUnion, staffId, recentSince, cap);
            List<CaughtFile> out = new ArrayList<>();
            int unparsed = 0;
            String unparsedName = "";
            int unparsedBytes = 0;
            for (GroupFile file : picked) {
                byte[] bytes = download(token, spaceId, unionId, file);
                if (imagesOnly && !OrderFileContentParser.looksLikeImage(file.name(), bytes)) {
                    continue;
                }
                List<String> texts = bytes == null ? List.of() : parseBytes(file.name(), bytes);
                String joined = String.join("\n\n", texts).trim();
                if (!StringUtils.hasText(joined)) {
                    unparsed++;
                    unparsedName = file.name();
                    unparsedBytes = bytes == null ? 0 : bytes.length;
                }
                out.add(new CaughtFile(file.id(), file.name(), joined, 0L));
            }
            String note = "";
            if (out.isEmpty()) {
                note = listed.isEmpty()
                        ? "群文件空间里没有最近的文件。"
                        : "群文件里没有对上你刚发的文件。";
            } else if (unparsed == out.size()) {
                note = "找到了文件「" + unparsedName + "」，已下载 " + unparsedBytes
                        + " 字节，但没有读出订单行。";
            }
            log.info("bare @ sender files cid={} staff={} union={} listed={} picked={} unparsed={}",
                    openConversationId, staffId, StringUtils.hasText(senderUnion), listed.size(), out.size(), unparsed);
            return new SenderPull(out, note);
        } catch (Exception ex) {
            log.warn("bare @ sender files failed cid={}: {}", openConversationId, ex.getMessage());
            String msg = ex.getMessage() == null ? "" : ex.getMessage();
            return new SenderPull(List.of(), StringUtils.hasText(msg) ? msg : "读取群文件失败。");
        }
    }

    private List<GroupFile> listRecentFiles(String token, String spaceId, String unionId, LocalDateTime windowStart)
            throws Exception {
        List<GroupFile> out = new ArrayList<>();
        java.util.Set<String> seen = new LinkedHashSet<>();
        collectListAll(out, seen, token, spaceId, unionId, windowStart);
        return out;
    }

    static List<GroupFile> pickSenderFiles(List<GroupFile> files, String unionId, String staffId,
                                           Instant recentSince, int cap) {
        if (files == null || cap <= 0) {
            return List.of();
        }
        List<GroupFile> matched = new ArrayList<>();
        List<GroupFile> recent = new ArrayList<>();
        for (GroupFile file : files) {
            if (file == null || !StringUtils.hasText(file.id())) {
                continue;
            }
            if (sameFileSender(file.creatorId(), unionId, staffId)) {
                matched.add(file);
            }
            Instant time = parseTime(file.createTime());
            if (time == null || !time.isBefore(recentSince)) {
                recent.add(file);
            }
        }
        List<GroupFile> source = matched.isEmpty() ? recent : matched;
        if (source.size() <= cap) {
            return source;
        }
        return new ArrayList<>(source.subList(0, cap));
    }

    private List<GroupFile> listWindowFiles(String token, String spaceId, String unionId, LocalDateTime windowStart)
            throws Exception {
        List<GroupFile> out = new ArrayList<>();
        java.util.Set<String> seen = new LinkedHashSet<>();
        // 群里直接发送的文件在空间根目录。根目录列不到时再平铺补一次。
        try {
            collectDentries(out, seen, token, spaceId, unionId, "0", windowStart, 0);
        } catch (IllegalStateException ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("企业存储")) {
                throw ex;
            }
            log.info("group root files skipped space={}: {}", spaceId, ex.getMessage());
        }
        if (out.isEmpty()) {
            collectListAll(out, seen, token, spaceId, unionId, windowStart);
        }
        return out;
    }

    private void collectDentries(List<GroupFile> out, java.util.Set<String> seen, String token, String spaceId,
                                 String unionId, String parentId, LocalDateTime windowStart, int depth)
            throws Exception {
        String next = "";
        Instant start = windowStart.atZone(SHANGHAI).toInstant();
        for (int page = 0; page < Math.max(1, properties.getChatPullPageLimit()); page++) {
            String url = "https://api.dingtalk.com/v1.0/storage/spaces/" + enc(spaceId)
                    + "/dentries?parentId=" + enc(parentId)
                    + "&unionId=" + enc(unionId)
                    + "&maxResults=50&orderBy=MODIFIED_TIME&order=DESC";
            if (StringUtils.hasText(next)) {
                url += "&nextToken=" + enc(next);
            }
            JsonNode json = get(token, url);
            assertStorageReadable(json);
            JsonNode dentries = json.path("dentries");
            boolean olderThanWindow = false;
            if (dentries.isArray()) {
                for (JsonNode item : dentries) {
                    String type = item.path("type").asText("");
                    if ("FOLDER".equalsIgnoreCase(type) && depth < 1) {
                        Instant folderTime = latestTime(item);
                        if (folderTime == null || !folderTime.isBefore(start)) {
                            collectDentries(out, seen, token, spaceId, unionId, item.path("id").asText(""),
                                    windowStart, depth + 1);
                        }
                        continue;
                    }
                    if (acceptFile(out, seen, item, start)) {
                        return;
                    }
                    if (fileOlderThan(item, start)) {
                        olderThanWindow = true;
                    }
                }
            }
            next = json.path("nextToken").asText("");
            if (!StringUtils.hasText(next) || olderThanWindow || out.size() >= MAX_FILES) {
                break;
            }
        }
    }

    private void collectListAll(List<GroupFile> out, java.util.Set<String> seen, String token, String spaceId,
                                String unionId, LocalDateTime windowStart) throws Exception {
        String next = "";
        Instant start = windowStart.atZone(SHANGHAI).toInstant();
        for (int page = 0; page < Math.max(1, properties.getChatPullPageLimit()); page++) {
            ObjectNode body = objectMapper.createObjectNode();
            ObjectNode option = body.putObject("option");
            option.put("maxResults", 50);
            option.put("order", "DESC");
            if (StringUtils.hasText(next)) {
                option.put("nextToken", next);
            }
            JsonNode json = post(token,
                    "https://api.dingtalk.com/v1.0/storage/spaces/" + enc(spaceId)
                            + "/dentries/listAll?unionId=" + enc(unionId),
                    body);
            assertStorageReadable(json);
            JsonNode dentries = json.path("dentries");
            boolean olderThanWindow = false;
            if (dentries.isArray()) {
                for (JsonNode item : dentries) {
                    if (acceptFile(out, seen, item, start)) {
                        return;
                    }
                    if (fileOlderThan(item, start)) {
                        olderThanWindow = true;
                    }
                }
            }
            next = json.path("nextToken").asText("");
            if (!StringUtils.hasText(next) || olderThanWindow) {
                break;
            }
        }
    }

    /** @return 已经收满 */
    private static boolean acceptFile(List<GroupFile> out, java.util.Set<String> seen, JsonNode item, Instant start) {
        if (item == null || !"FILE".equalsIgnoreCase(item.path("type").asText())) {
            return out.size() >= MAX_FILES;
        }
        String status = item.path("status").asText("NORMAL");
        if (StringUtils.hasText(status) && !"NORMAL".equalsIgnoreCase(status)) {
            return out.size() >= MAX_FILES;
        }
        String name = item.path("name").asText("");
        if (skipGenerated(name) || fileOlderThan(item, start)) {
            return out.size() >= MAX_FILES;
        }
        long size = item.path("size").asLong(0);
        if (size > MAX_BYTES) {
            return out.size() >= MAX_FILES;
        }
        String id = item.path("id").asText("");
        if (!StringUtils.hasText(id) || !seen.add(id)) {
            return out.size() >= MAX_FILES;
        }
        String time = item.path("modifiedTime").asText("");
        if (!StringUtils.hasText(time)) {
            time = item.path("createTime").asText("");
        }
        out.add(new GroupFile(id, name, time, size, creatorOf(item)));
        return out.size() >= MAX_FILES;
    }

    /** 打开群文件空间时，先用刚 @ 的发送人。历史发言人打不开这个群的空间。 */
    static List<String> senderFirst(String senderUnion, List<String> others) {
        List<String> out = new ArrayList<>();
        if (StringUtils.hasText(senderUnion)) {
            out.add(senderUnion.trim());
        }
        if (others != null) {
            for (String id : others) {
                if (StringUtils.hasText(id) && !out.contains(id.trim())) {
                    out.add(id.trim());
                }
            }
        }
        return out;
    }

    /** 群里直接发的订单截图。表格、文档不在纯 @ 时补收。 */
    static boolean senderImageCandidate(String name) {
        if (!StringUtils.hasText(name) || skipGenerated(name)) {
            return false;
        }
        String lower = name.trim().toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".xlsx") || lower.endsWith(".xls") || lower.endsWith(".xlsm")
                || lower.endsWith(".et") || lower.endsWith(".csv")
                || lower.endsWith(".pdf") || lower.endsWith(".doc") || lower.endsWith(".docx")
                || lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z")) {
            return false;
        }
        return OrderFileContentParser.looksLikeImage(name, null) || lower.lastIndexOf('.') < 0;
    }

    /** 群文件创建者可能是 unionId，也可能是员工 userId。 */
    static boolean sameFileSender(String creatorId, String unionId, String staffId) {
        if (!StringUtils.hasText(creatorId)) {
            return false;
        }
        String creator = creatorId.trim();
        return creator.equals(unionId == null ? "" : unionId.trim())
                || creator.equals(staffId == null ? "" : staffId.trim());
    }

    private static String personId(JsonNode person) {
        if (person == null || !person.isObject()) {
            return "";
        }
        String id = firstText(person, "unionId", "userId", "staffId");
        return id == null ? "" : id;
    }

    private static String firstText(JsonNode node, String... fields) {
        if (node == null) {
            return "";
        }
        for (String field : fields) {
            String value = node.path(field).asText("");
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return "";
    }

    static String creatorOf(JsonNode item) {
        if (item == null) {
            return "";
        }
        String id = firstText(item, "creatorId", "modifierId", "ownerId");
        if (!StringUtils.hasText(id)) {
            id = personId(item.path("creator"));
        }
        if (!StringUtils.hasText(id)) {
            id = personId(item.path("modifier"));
        }
        return id == null ? "" : id.trim();
    }

    private static boolean fileOlderThan(JsonNode item, Instant start) {
        Instant created = parseTime(item.path("createTime").asText(""));
        Instant modified = parseTime(item.path("modifiedTime").asText(""));
        boolean createdOld = created != null && created.isBefore(start);
        boolean modifiedOld = modified != null && modified.isBefore(start);
        if (created == null && modified == null) {
            return false;
        }
        if (created == null) {
            return modifiedOld;
        }
        if (modified == null) {
            return createdOld;
        }
        return createdOld && modifiedOld;
    }

    private static Instant latestTime(JsonNode item) {
        Instant created = parseTime(item.path("createTime").asText(""));
        Instant modified = parseTime(item.path("modifiedTime").asText(""));
        if (created == null) {
            return modified;
        }
        if (modified == null || created.isAfter(modified)) {
            return created;
        }
        return modified;
    }

    private static void assertStorageReadable(JsonNode json) {
        if (json == null) {
            return;
        }
        String text = (json.path("code").asText("") + " " + json.path("message").asText("")
                + " " + json.toString()).toLowerCase();
        if (text.contains("storage.file.read") || text.contains("企业存储文件读")) {
            throw new IllegalStateException("小灵通还需开通「企业存储文件读权限」，才能列出群里直接发送的发货单");
        }
        if (text.contains("storage.download") || text.contains("下载信息")) {
            throw new IllegalStateException("小灵通还需开通「企业存储文件下载信息读权限」，才能下载群里的发货单");
        }
        int status = json.path("httpStatus").asInt(0);
        if (status >= 400 && StringUtils.hasText(json.path("message").asText())) {
            throw new IllegalStateException(json.path("message").asText());
        }
    }

    private byte[] download(String token, String spaceId, String unionId, GroupFile file) throws Exception {
        if (!StringUtils.hasText(file.id())) {
            return null;
        }
        StringBuilder problems = new StringBuilder();
        java.util.Set<String> tried = new java.util.LinkedHashSet<>();
        for (boolean intranet : new boolean[]{true, false}) {
            ObjectNode body = objectMapper.createObjectNode();
            ObjectNode option = body.putObject("option");
            option.put("preferIntranet", intranet);
            JsonNode json = post(token,
                    "https://api.dingtalk.com/v1.0/storage/spaces/" + enc(spaceId)
                            + "/dentries/" + enc(file.id()) + "/downloadInfos/query?unionId=" + enc(unionId),
                    body);
            JsonNode info = json.path("headerSignatureInfo");
            if (!info.isObject() || info.isMissingNode()) {
                info = json.path("headerSignatureDownloadInfo");
            }
            List<String> urls = downloadUrls(info);
            if (urls.isEmpty()) {
                appendProblem(problems, intranet ? "内网下载没有地址" : "公网下载没有地址");
                continue;
            }
            Map<String, String> headers = signatureHeaders(info.path("headers"));
            for (String url : urls) {
                for (String absolute : candidateUrls(url)) {
                    if (!tried.add(absolute)) {
                        continue;
                    }
                    // 张家口内网地址只在同地域专有网络里能通。这台机器连不上，对象和公网是同一份。
                    if (urlHost(absolute).contains("-internal.")) {
                        continue;
                    }
                    SignedFetch fetched;
                    try {
                        fetched = fetchSigned(absolute, headers, SignatureRelay.ALL_HOPS);
                    } catch (IllegalArgumentException ex) {
                        appendProblem(problems, ex.getMessage() == null ? "下载地址无效" : ex.getMessage());
                        log.info("group file download url rejected name={} host={}", file.name(), urlHost(absolute));
                        continue;
                    } catch (IOException ex) {
                        appendProblem(problems, urlHost(absolute) + " 连接失败");
                        log.info("group file download connect failed name={} host={} msg={}",
                                file.name(), urlHost(absolute), ex.getMessage());
                        continue;
                    }
                    byte[] got = unwrapStoredFile(fetched.body());
                    if (acceptableDownload(file.name(), file.size(), got)) {
                        log.info("group file downloaded name={} listed={} got={} status={} host={}",
                                file.name(), file.size(), got.length, fetched.status(), urlHost(absolute));
                        return got;
                    }
                    String type = fetched.contentType() == null ? "" : fetched.contentType();
                    if (fetched.status() == 200 && file.size() > 0 && got.length == file.size()) {
                        log.info("group file object is not a spreadsheet name={} listed={} type={} hex={} hint={}",
                                file.name(), file.size(), type, hexPrefix(got), bodyHint(got));
                    }
                    String detail = "HTTP " + fetched.status()
                            + (type.isBlank() ? "" : " " + type)
                            + " 清单" + file.size() + " " + bodyHint(got);
                    appendProblem(problems, detail);
                    log.info("group file download rejected name={} listed={} status={} type={} host={} hex={} hint={}",
                            file.name(), file.size(), fetched.status(), type, urlHost(absolute),
                            hexPrefix(got), bodyHint(got));
                }
            }
        }
        throw new IllegalStateException("群文件「" + file.name() + "」下载到的不是表格。" + problems);
    }

    private static void appendProblem(StringBuilder problems, String text) {
        if (!StringUtils.hasText(text) || problems.indexOf(text) >= 0) {
            return;
        }
        if (problems.length() > 0) {
            problems.append("；");
        }
        problems.append(text);
    }

    /**
     * 钉钉下载地址会 302 到另一台 OSS。自动跳转会丢掉签名头，这里自己跟，并按 relay 决定签名头带到哪一跳。
     * 用 HttpClient 发送，避免 HttpURLConnection 静默丢掉 Date 一类签名头。
     */
    static SignedFetch fetchSigned(String url, Map<String, String> headers) throws IOException {
        return fetchSigned(url, headers, SignatureRelay.ALL_HOPS);
    }

    static SignedFetch fetchSigned(String url, Map<String, String> headers, SignatureRelay relay) throws IOException {
        String current = absoluteHttpUrl(url);
        String firstHost = urlHost(current);
        SignatureRelay mode = relay == null ? SignatureRelay.ALL_HOPS : relay;
        for (int hop = 0; hop < 5; hop++) {
            URI uri = httpUri(current);
            boolean sendHeaders = switch (mode) {
                case NONE -> false;
                case FIRST_HOST -> firstHost.equalsIgnoreCase(urlHost(current));
                case ALL_HOPS -> true;
            };
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(40))
                    .GET();
            try {
                builder.header("Accept-Encoding", "identity");
            } catch (IllegalArgumentException ignored) {
                // 个别 JDK 不允许手写这个头，缺省即可。
            }
            if (sendHeaders && headers != null) {
                for (Map.Entry<String, String> header : headers.entrySet()) {
                    try {
                        builder.header(header.getKey(), header.getValue());
                    } catch (IllegalArgumentException ignored) {
                        // 受限头留给客户端自己填。
                    }
                }
            }
            HttpResponse<byte[]> response;
            try {
                response = SIGNED_HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("下载被中断");
            }
            int status = response.statusCode();
            if (status >= 300 && status < 400) {
                String location = response.headers().firstValue("location").orElse("");
                if (!StringUtils.hasText(location)) {
                    return new SignedFetch(status, new byte[0]);
                }
                current = absoluteHttpUrl(uri.resolve(location.trim()).toString());
                continue;
            }
            byte[] got = response.body() == null ? new byte[0] : response.body();
            if (got.length > MAX_BYTES) {
                throw new IllegalStateException("群文件超过 10MB");
            }
            String type = response.headers().firstValue("content-type").orElse("");
            return new SignedFetch(status, got, type);
        }
        return new SignedFetch(0, new byte[0]);
    }

    record SignedFetch(int status, byte[] body, String contentType) {
        SignedFetch(int status, byte[] body) {
            this(status, body == null ? new byte[0] : body, "");
        }
    }

    /**
     * 钉钉有时给的下载地址没有协议，形如 {@code //oss.../a.xlsx}。
     * 内网域名 {@code *-internal.aliyuncs.com} 必须原样请求，签名含主机名，改成公网会 403。
     * 公网兜底见 {@link #candidateUrls}。
     */
    static String absoluteHttpUrl(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.startsWith("//")) {
            text = "https:" + text;
        } else {
            int scheme = text.indexOf("://");
            boolean hasScheme = scheme > 0 && scheme < 12 && !text.substring(0, scheme).contains("/");
            if (!hasScheme) {
                int slash = text.indexOf('/');
                int dot = text.indexOf('.');
                if (dot > 0 && (slash < 0 || dot < slash) && !text.contains(" ")) {
                    text = "https://" + text;
                }
            }
        }
        return text;
    }

    /** 先内网原地址，连不上再换同地域公网。 */
    static List<String> candidateUrls(String raw) {
        String kept = absoluteHttpUrl(raw);
        String pub = kept.replace("-internal.aliyuncs.com", ".aliyuncs.com");
        if (kept.equals(pub)) {
            return List.of(kept);
        }
        return List.of(kept, pub);
    }

    private static URI httpUri(String url) {
        String absolute = absoluteHttpUrl(url);
        URI uri;
        try {
            uri = URI.create(absolute);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("下载地址无效");
        }
        if (!uri.isAbsolute()) {
            throw new IllegalArgumentException("下载地址不是完整链接");
        }
        return uri;
    }

    private static String urlHost(String url) {
        try {
            URI uri = URI.create(absoluteHttpUrl(url));
            return uri.getHost() == null ? "" : uri.getHost();
        } catch (Exception ex) {
            return "";
        }
    }

    static List<String> downloadUrls(JsonNode info) {
        List<String> urls = new ArrayList<>();
        if (info == null) {
            return urls;
        }
        addUrls(urls, info.path("resourceUrls"));
        addUrls(urls, info.path("internalResourceUrls"));
        String one = info.path("resourceUrl").asText("");
        if (StringUtils.hasText(one) && !urls.contains(one.trim())) {
            urls.add(one.trim());
        }
        return urls;
    }

    private static void addUrls(List<String> urls, JsonNode node) {
        if (node == null || !node.isArray()) {
            return;
        }
        for (JsonNode item : node) {
            String url = item.asText("");
            if (StringUtils.hasText(url) && !urls.contains(url.trim())) {
                urls.add(url.trim());
            }
        }
    }

    /** headers 的值有时是字符串，有时是数组。数组用 asText 会变成空，签名就失效。 */
    static Map<String, String> signatureHeaders(JsonNode headers) {
        Map<String, String> out = new LinkedHashMap<>();
        if (headers == null || !headers.isObject()) {
            return out;
        }
        Iterator<Map.Entry<String, JsonNode>> it = headers.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> entry = it.next();
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            if (!StringUtils.hasText(key) || restrictedHeader(key)) {
                continue;
            }
            String value = headerText(entry.getValue()).trim();
            if (StringUtils.hasText(value)) {
                out.put(key, value);
            }
        }
        return out;
    }

    private static boolean restrictedHeader(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        return lower.equals("host") || lower.equals("connection") || lower.equals("content-length")
                || lower.equals("expect") || lower.equals("upgrade") || lower.equals("transfer-encoding");
    }

    static String headerText(JsonNode node) {
        if (node == null || node.isNull()) {
            return "";
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                String text = headerText(item);
                if (StringUtils.hasText(text)) {
                    return text;
                }
            }
            return "";
        }
        return node.asText("");
    }

    /**
     * 群文件空间拿到的正文有时是 gzip、deflate，或前面多了一小段固定头（两次不同文件都是「......Xs」）。
     * 单聊的 downloadCode 链接会直接给出表格；这里把同一份内容还原成 PK / OLE 再解析。
     */
    static byte[] unwrapStoredFile(byte[] body) {
        if (body == null || body.length < 8) {
            return body;
        }
        if (officeAt(body, 0)) {
            return body;
        }
        int gz = indexOf(body, new byte[]{0x1F, (byte) 0x8B}, 64);
        if (gz > 0) {
            byte[] shifted = gunzip(java.util.Arrays.copyOfRange(body, gz, body.length));
            if (officeAt(shifted, 0)) {
                return shifted;
            }
        }
        int limit = Math.min(32, body.length - 8);
        for (int off = 0; off <= limit; off++) {
            byte[] sliced = off == 0 ? body : java.util.Arrays.copyOfRange(body, off, body.length);
            byte[] got = inflateOffice(sliced);
            if (got != null) {
                return got;
            }
        }
        int pk = indexOf(body, new byte[]{'P', 'K', 3, 4}, body.length);
        if (pk > 0) {
            return java.util.Arrays.copyOfRange(body, pk, body.length);
        }
        int ole = indexOf(body, new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0}, body.length);
        if (ole > 0) {
            return java.util.Arrays.copyOfRange(body, ole, body.length);
        }
        return body;
    }

    /** gzip、zlib 或 raw deflate 整段解开后恰好是表格时才收下。解到一半的不算。 */
    private static byte[] inflateOffice(byte[] body) {
        byte[] gzip = gunzip(body);
        if (officeAt(gzip, 0)) {
            return gzip;
        }
        byte[] zlib = inflateFull(body, false);
        if (officeAt(zlib, 0)) {
            return zlib;
        }
        byte[] raw = inflateFull(body, true);
        if (officeAt(raw, 0)) {
            return raw;
        }
        return null;
    }

    private static byte[] gunzip(byte[] body) {
        if (body == null || body.length < 2 || (body[0] & 0xFF) != 0x1F || (body[1] & 0xFF) != 0x8B) {
            return new byte[0];
        }
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
            return in.readNBytes(MAX_BYTES + 1);
        } catch (IOException ex) {
            return new byte[0];
        }
    }

    private static byte[] inflateFull(byte[] body, boolean nowrap) {
        if (body == null || body.length < 2) {
            return new byte[0];
        }
        Inflater inflater = new Inflater(nowrap);
        try {
            inflater.setInput(body);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            while (!inflater.finished()) {
                int n;
                try {
                    n = inflater.inflate(buf);
                } catch (DataFormatException ex) {
                    return new byte[0];
                }
                if (n <= 0) {
                    return new byte[0];
                }
                out.write(buf, 0, n);
                if (out.size() > MAX_BYTES) {
                    return new byte[0];
                }
            }
            if (inflater.getRemaining() != 0 || out.size() < 8) {
                return new byte[0];
            }
            return out.toByteArray();
        } finally {
            inflater.end();
        }
    }

    private static boolean officeAt(byte[] body, int offset) {
        if (body == null || offset < 0 || body.length < offset + 4) {
            return false;
        }
        return (body[offset] == 'P' && body[offset + 1] == 'K')
                || ((body[offset] & 0xFF) == 0xD0 && (body[offset + 1] & 0xFF) == 0xCF
                && (body[offset + 2] & 0xFF) == 0x11 && (body[offset + 3] & 0xFF) == 0xE0);
    }

    private static int indexOf(byte[] body, byte[] needle, int limit) {
        if (body == null || needle == null || needle.length == 0) {
            return -1;
        }
        int end = Math.min(body.length, Math.max(0, limit));
        for (int i = 0; i + needle.length <= end; i++) {
            boolean match = true;
            for (int j = 0; j < needle.length; j++) {
                if (body[i + j] != needle[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return i;
            }
        }
        return -1;
    }

    static byte[] ungzipIfNeeded(byte[] body) {
        if (body == null || body.length < 2 || (body[0] & 0xFF) != 0x1F || (body[1] & 0xFF) != 0x8B) {
            return body;
        }
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
            return in.readNBytes(MAX_BYTES + 1);
        } catch (IOException ex) {
            return body;
        }
    }

    static boolean acceptableDownload(String name, long listedSize, byte[] body) {
        if (body == null || body.length < 8 || body.length > MAX_BYTES || looksLikeErrorPage(body)) {
            return false;
        }
        if (OrderFileContentParser.looksLikeImage(name, body)) {
            return true;
        }
        boolean zip = body[0] == 'P' && body[1] == 'K';
        boolean ole = (body[0] & 0xFF) == 0xD0 && (body[1] & 0xFF) == 0xCF;
        boolean pdf = body[0] == '%' && body[1] == 'P' && body[2] == 'D' && body[3] == 'F';
        if (!zip && !ole && !pdf) {
            return false;
        }
        if (listedSize > 512 && body.length + 512 < listedSize && body.length * 2 < listedSize) {
            return false;
        }
        return true;
    }

    static boolean looksLikeErrorPage(byte[] body) {
        int n = Math.min(body.length, 180);
        String head = new String(body, 0, n, StandardCharsets.UTF_8).stripLeading().toLowerCase(Locale.ROOT);
        return head.startsWith("<") || head.startsWith("{") || head.startsWith("[")
                || head.contains("<error") || head.contains("accessdenied") || head.contains("<html");
    }

    static String bodyHint(byte[] body) {
        if (body == null || body.length == 0) {
            return "空内容";
        }
        int n = Math.min(body.length, 40);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            int c = body[i] & 0xFF;
            sb.append(c >= 32 && c < 127 ? (char) c : '.');
        }
        return body.length + "字节，开头 " + sb;
    }

    private static String hexPrefix(byte[] body) {
        if (body == null || body.length == 0) {
            return "";
        }
        int n = Math.min(body.length, 8);
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) {
            sb.append(String.format("%02x", body[i]));
        }
        return sb.toString();
    }

    /**
     * 只跳过机器人回群的 ERP 导入表。客户转发的「发货单-时间.xlsx」是订单来源，必须读取。
     * 钉钉发文件不能 @，这些文件不会进回调，只能从群文件空间补读。
     */
    public static boolean skipGenerated(String name) {
        if (!StringUtils.hasText(name)) {
            return true;
        }
        String n = name.trim();
        String lower = n.toLowerCase();
        return lower.endsWith(".dlnk")
                || n.startsWith("ERP精品导入-")
                || n.startsWith("ERP冷鲜顺丰导入-")
                || n.contains("精品门店订单导入")
                || n.contains("冷鲜顺丰导入");
    }

    private static Instant parseTime(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String text = raw.trim();
        try {
            return Instant.parse(text);
        } catch (Exception ignored) {
            // continue
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (Exception ignored) {
            // continue
        }
        try {
            return LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME).atZone(SHANGHAI).toInstant();
        } catch (Exception ignored) {
            return null;
        }
    }

    private JsonNode get(String token, String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(25))
                .header("x-acs-dingtalk-access-token", token)
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        String raw = response.body() == null ? "" : response.body();
        JsonNode json = objectMapper.readTree(StringUtils.hasText(raw) ? raw : "{}");
        if (response.statusCode() >= 400 && json instanceof ObjectNode obj) {
            obj.put("httpStatus", response.statusCode());
        }
        return json;
    }

    private JsonNode post(String token, String url, ObjectNode body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(25))
                .header("Content-Type", "application/json")
                .header("x-acs-dingtalk-access-token", token)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        String raw = response.body() == null ? "" : response.body();
        JsonNode json = objectMapper.readTree(StringUtils.hasText(raw) ? raw : "{}");
        if (response.statusCode() >= 400 && json instanceof ObjectNode obj) {
            obj.put("httpStatus", response.statusCode());
        }
        return json;
    }

    private String accessToken(DingTalkAppService.Credential credential) throws Exception {
        String cacheKey = "new:" + credential.clientId();
        CachedToken cached = tokenCache.get(cacheKey);
        if (cached != null && cached.alive()) {
            return cached.token();
        }
        ObjectNode body = objectMapper.createObjectNode();
        body.put("appKey", credential.clientId());
        body.put("appSecret", credential.clientSecret());
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://api.dingtalk.com/v1.0/oauth2/accessToken"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode json = objectMapper.readTree(response.body() == null ? "{}" : response.body());
        String token = json.path("accessToken").asText("");
        if (!StringUtils.hasText(token)) {
            throw new IllegalStateException("获取钉钉访问凭证失败");
        }
        rememberToken(cacheKey, token, json.path("expireIn").asLong(json.path("expire_in").asLong(7200)));
        return token;
    }

    private String oldAccessToken(DingTalkAppService.Credential cred) throws Exception {
        if (cred == null) {
            return "";
        }
        String cacheKey = "old:" + cred.clientId();
        CachedToken cached = tokenCache.get(cacheKey);
        if (cached != null && cached.alive()) {
            return cached.token();
        }
        String url = "https://oapi.dingtalk.com/gettoken?appkey=" + enc(cred.clientId())
                + "&appsecret=" + enc(cred.clientSecret());
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode json = objectMapper.readTree(response.body() == null ? "{}" : response.body());
        String token = json.path("access_token").asText("");
        if (StringUtils.hasText(token)) {
            rememberToken(cacheKey, token, json.path("expires_in").asLong(json.path("expireIn").asLong(7200)));
        }
        return token;
    }

    private void rememberToken(String cacheKey, String token, long expireSeconds) {
        long live = Math.max(60, expireSeconds - 300);
        tokenCache.put(cacheKey, new CachedToken(token, Instant.now().plusSeconds(live)));
    }

    private String unionIdOf(String accessToken, String userId) {
        if (!StringUtils.hasText(accessToken) || !StringUtils.hasText(userId)) {
            return "";
        }
        String cached = unionIdCache.get(userId.trim());
        if (StringUtils.hasText(cached)) {
            return cached;
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("userid", userId.trim());
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://oapi.dingtalk.com/topapi/v2/user/get?access_token=" + enc(accessToken)))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode json = objectMapper.readTree(response.body() == null ? "{}" : response.body());
            String unionId = json.path("result").path("unionid").asText("");
            if (StringUtils.hasText(unionId)) {
                unionIdCache.put(userId.trim(), unionId);
            }
            return unionId;
        } catch (Exception ex) {
            return "";
        }
    }

    /**
     * 群文件空间固定用小灵通（钉钉主应用）的凭证。
     * ERP 订单助手不在下单群，也没有群文件读取权限，不能拿当前会话的机器人身份去查。
     */
    private DingTalkAppService.Credential xiaolingTongCredential() {
        DingTalkAppService.Credential stored = dingTalkAppService.credential();
        if (stored == null && dingTalkProperties.isEnabled()
                && StringUtils.hasText(dingTalkProperties.getClientId())
                && StringUtils.hasText(dingTalkProperties.getClientSecret())) {
            stored = new DingTalkAppService.Credential(
                    dingTalkProperties.getClientId().trim(), dingTalkProperties.getClientSecret().trim());
        }
        if (stored == null || !StringUtils.hasText(stored.clientId())) {
            return null;
        }
        if (erpRobotService.isErpRobot(stored.clientId()) || shipRobotService.isShipRobot(stored.clientId())) {
            log.warn("群文件拒绝使用 ERP/发货单机器人凭证 clientId={}", stored.clientId());
            return null;
        }
        return stored;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String brief(JsonNode json) {
        if (json == null) {
            return "";
        }
        String msg = json.path("message").asText(json.path("errmsg").asText(json.path("code").asText("")));
        return msg == null ? "" : msg;
    }
}
