package com.base.admin.service;

import com.base.admin.config.DingTalkProperties;
import com.base.admin.robot.RobotCallContext;
import com.base.admin.robot.order.OrderErpRobotService;
import com.base.admin.robot.order.OrderShipRobotService;
import com.base.admin.domain.vo.DingTalkDirectoryUserVO;
import com.base.admin.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
@Slf4j
public class DingTalkCalendarClient {

    private static final DateTimeFormatter DING_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final DingTalkProperties properties;
    private final DingTalkAppService dingTalkAppService;
    private final OrderShipRobotService orderShipRobotService;
    private final OrderErpRobotService orderErpRobotService;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;
    private final DingTalkOpenApiGuard openApiGuard;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();

    private record CachedToken(String token, long expireAtMs) {
        boolean alive() {
            return StringUtils.hasText(token) && expireAtMs > System.currentTimeMillis();
        }
    }

    public CalendarCall createEvent(String unionId, String title, String description, LocalDateTime start,
                                    int durationMin, String location) {
        return createEvent(unionId, title, description, start, durationMin, location, List.of(), false, null);
    }

    /**
     * 在 owner 的主日历建日程；attendeeUnionIds 为额外参与人 unionId（不含 owner 也可再传）。
     * onlineMeeting=true 时写入钉钉日程扩展字段，尽量拉起线上会议能力。
     */
    public CalendarCall createEvent(String ownerUnionId, String title, String description, LocalDateTime start,
                                    int durationMin, String location, List<String> attendeeUnionIds, boolean onlineMeeting) {
        return createEvent(ownerUnionId, title, description, start, durationMin, location, attendeeUnionIds,
                onlineMeeting, null);
    }

    /**
     * @param richTextHtml 可选；用于简历链接卡片等富文本。为空时由 plain description 自动转 HTML。
     */
    public CalendarCall createEvent(String ownerUnionId, String title, String description, LocalDateTime start,
                                    int durationMin, String location, List<String> attendeeUnionIds,
                                    boolean onlineMeeting, String richTextHtml) {
        if (!ready()) {
            return CalendarCall.fail("钉钉未配置。请到「系统管理 → 钉钉应用配置」填写并启用");
        }
        if (!StringUtils.hasText(ownerUnionId)) {
            return CalendarCall.fail("没有钉钉 unionId，不能建日程");
        }
        try {
            String token = accessToken();
            ObjectNode body = objectMapper.createObjectNode();
            body.put("summary", title);
            applyEventDescription(body, description, richTextHtml);
            body.put("isAllDay", false);
            body.set("start", timeNode(start));
            body.set("end", timeNode(start.plusMinutes(Math.max(durationMin, 15))));
            if (StringUtils.hasText(location)) {
                ObjectNode place = objectMapper.createObjectNode();
                place.put("displayName", location.trim());
                body.set("location", place);
            }
            ArrayNode attendees = body.putArray("attendees");
            java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
            ids.add(ownerUnionId.trim());
            if (attendeeUnionIds != null) {
                for (String id : attendeeUnionIds) {
                    if (StringUtils.hasText(id)) {
                        ids.add(id.trim());
                    }
                }
            }
            for (String id : ids) {
                ObjectNode attendee = objectMapper.createObjectNode();
                attendee.put("id", id);
                attendees.add(attendee);
            }
            if (onlineMeeting) {
                ObjectNode extra = objectMapper.createObjectNode();
                extra.put("onlineMeetingOpen", true);
                body.set("extra", extra);
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.dingtalk.com/v1.0/calendar/users/" + encode(ownerUnionId) + "/calendars/primary/events"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("x-acs-dingtalk-access-token", token)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                return CalendarCall.fail("钉钉创建日程失败：" + response.body(), response.body());
            }
            JsonNode json = objectMapper.readTree(response.body());
            String eventId = json.path("id").asText("");
            if (!StringUtils.hasText(eventId)) {
                return CalendarCall.fail("钉钉未返回日程 ID", response.body());
            }
            return CalendarCall.ok(eventId, response.body());
        } catch (Exception ex) {
            return CalendarCall.fail("钉钉创建日程失败：" + ex.getMessage());
        }
    }

    /**
     * 钉钉日程接口本身不支持附件。创建日程后改为：工作通知发流程说明 + 把简历当文件消息发给面试官。
     */
    public NoticeCall notifyInterview(String dingUserId, String markdownTitle, String markdownText,
                                      Path resumeFile, String resumeFileName) {
        if (!ready()) {
            return NoticeCall.fail("钉钉未配置");
        }
        if (!StringUtils.hasText(dingUserId)) {
            return NoticeCall.fail("面试官没有钉钉 userid，不能发工作通知");
        }
        Long agentId = dingTalkAppService.agentId();
        if (agentId == null) {
            return NoticeCall.fail("钉钉应用未配置 AgentId，不能发工作通知");
        }
        try {
            String token = legacyToken(credential());
            sendWorkNotice(token, agentId, dingUserId, markdownMsg(markdownTitle, markdownText));
            boolean resumeSent = false;
            if (resumeFile != null && Files.isRegularFile(resumeFile)) {
                String mediaId = uploadMedia(token, resumeFile, resumeFileName);
                sendWorkNotice(token, agentId, dingUserId, fileMsg(mediaId));
                resumeSent = true;
            }
            return NoticeCall.ok(resumeSent);
        } catch (BusinessException ex) {
            return NoticeCall.fail(ex.getMessage());
        } catch (Exception ex) {
            return NoticeCall.fail("发送钉钉工作通知失败：" + ex.getMessage());
        }
    }

    /** 纯 Markdown 工作通知（无附件） */
    public NoticeCall notifyMarkdown(String dingUserId, String markdownTitle, String markdownText) {
        return notifyInterview(dingUserId, markdownTitle, markdownText, null, null);
    }

    /**
     * ActionCard 工作通知：正文 + 单按钮跳转（用于催评直达评价页）。
     */
    public NoticeCall notifyActionCard(String dingUserId, String title, String markdown,
                                       String buttonTitle, String buttonUrl) {
        if (!ready()) {
            return NoticeCall.fail("钉钉未配置");
        }
        if (!StringUtils.hasText(dingUserId)) {
            return NoticeCall.fail("面试官没有钉钉 userid，不能发工作通知");
        }
        Long agentId = dingTalkAppService.agentId();
        if (agentId == null) {
            return NoticeCall.fail("钉钉应用未配置 AgentId，不能发工作通知");
        }
        if (!StringUtils.hasText(buttonUrl)) {
            return NoticeCall.fail("缺少跳转链接");
        }
        try {
            String token = legacyToken(credential());
            sendWorkNotice(token, agentId, dingUserId,
                    actionCardMsg(title, markdown, buttonTitle, buttonUrl.trim()));
            return NoticeCall.ok(false);
        } catch (BusinessException ex) {
            return NoticeCall.fail(ex.getMessage());
        } catch (Exception ex) {
            return NoticeCall.fail("发送钉钉工作通知失败：" + ex.getMessage());
        }
    }

    /**
     * 企业机器人主动发群消息（需开放平台权限「企业内机器人发送消息」）。
     * robotCode 默认用 ClientId；msgKey=sampleMarkdown。
     */
    public NoticeCall sendRobotGroupMarkdown(String openConversationId, String title, String text) {
        return sendRobotGroupMarkdown(openConversationId, title, text, List.of());
    }

    /**
     * 群消息并尽量真实 @ 人。
     * <p>官方：OpenAPI {@code groupMessages/send} <b>暂不支持 @</b>。
     * 能真正 @ 到人（客户端显示 {@code @陶劲}）的方式是 sessionWebhook + {@code at.atUserIds}。
     * 入站时会缓存 webhook；未过期优先走 webhook。
     * <p>webhook 不可用时：群里明文写 {@code @姓名}（可读），并返回成功由调用方再发工作通知触达。
     */
    public NoticeCall sendRobotGroupMarkdown(String openConversationId, String title, String text,
                                             List<String> atUserIds) {
        return sendRobotGroupMarkdown(openConversationId, title, text, atUserIds, null);
    }

    public NoticeCall sendRobotGroupMarkdown(String openConversationId, String title, String text,
                                             List<String> atUserIds, List<String> atLabels) {
        if (!ready()) {
            return NoticeCall.fail("钉钉未配置");
        }
        if (!StringUtils.hasText(openConversationId)) {
            return NoticeCall.fail("缺少群 openConversationId");
        }
        String plain = (StringUtils.hasText(text) ? text : "").replace("  \n", "\n");
        String displayName = firstAtLabel(atLabels);
        List<String> cleanAtIds = new ArrayList<>();
        if (atUserIds != null) {
            for (String uid : atUserIds) {
                if (StringUtils.hasText(uid)) {
                    cleanAtIds.add(uid.trim());
                }
            }
        }

        // 1) sessionWebhook：唯一能真正 @ 且显示为人名的通道
        String webhook = findFreshGroupSessionWebhook(openConversationId.trim());
        if (StringUtils.hasText(webhook) && !cleanAtIds.isEmpty()) {
            try {
                StringBuilder content = new StringBuilder();
                for (String uid : cleanAtIds) {
                    content.append('@').append(uid).append(' ');
                }
                content.append('\n');
                if (StringUtils.hasText(title)) {
                    content.append(title).append('\n');
                }
                content.append(plain);
                ObjectNode root = objectMapper.createObjectNode();
                root.put("msgtype", "text");
                root.putObject("text").put("content", content.toString());
                ObjectNode at = root.putObject("at");
                at.put("isAtAll", false);
                ArrayNode atArr = at.putArray("atUserIds");
                for (String uid : cleanAtIds) {
                    atArr.add(uid);
                }
                postRobotSessionWebhook(webhook, root);
                return NoticeCall.ok(true);
            } catch (Exception ex) {
                log.warn("group sessionWebhook @ failed, fallback OpenAPI: {}", ex.getMessage());
            }
        }

        // 2) OpenAPI：不能真 @，正文用「@姓名」可读占位（勿写 @工号）
        try {
            DingTalkAppService.Credential cred = credential();
            if (cred == null || !StringUtils.hasText(cred.clientId())) {
                return NoticeCall.fail("钉钉 ClientId 未配置，无法发群消息");
            }
            StringBuilder openContent = new StringBuilder();
            if (StringUtils.hasText(displayName) && !looksLikeNumericId(displayName)) {
                openContent.append('@').append(displayName.trim()).append('\n');
            }
            if (StringUtils.hasText(title)) {
                openContent.append(title).append('\n');
            }
            openContent.append(plain);
            String token = accessToken(cred);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("robotCode", cred.clientId().trim());
            body.put("openConversationId", openConversationId.trim());
            body.put("msgKey", "sampleText");
            ObjectNode param = objectMapper.createObjectNode();
            param.put("content", openContent.toString());
            body.put("msgParam", objectMapper.writeValueAsString(param));
            apiPost(token, "https://api.dingtalk.com/v1.0/robot/groupMessages/send", body);
            // softAt=false：调用方应再给创建人发工作通知，否则无人被真正点到
            return NoticeCall.ok(false);
        } catch (BusinessException ex) {
            return NoticeCall.fail(ex.getMessage());
        } catch (Exception ex) {
            return NoticeCall.fail("机器人发群消息失败：" + ex.getMessage());
        }
    }

    /**
     * 群文件消息：先 media/upload，再 robot/groupMessages/send（msgKey=sampleFile）。
     * fileName 建议含扩展名；上传表单文件名用 ASCII 避免 40035。
     */
    public NoticeCall sendRobotGroupFile(String openConversationId, Path file, String displayFileName) {
        if (!ready()) {
            return NoticeCall.fail("钉钉未配置");
        }
        if (!StringUtils.hasText(openConversationId)) {
            return NoticeCall.fail("缺少群 openConversationId");
        }
        if (file == null || !Files.isRegularFile(file)) {
            return NoticeCall.fail("文件不存在");
        }
        try {
            DingTalkAppService.Credential cred = credential();
            if (cred == null || !StringUtils.hasText(cred.clientId())) {
                return NoticeCall.fail("钉钉 ClientId 未配置，无法发群文件");
            }
            String token = accessToken(cred);
            String shown = StringUtils.hasText(displayFileName) ? displayFileName.trim() : file.getFileName().toString();
            String ext = "";
            int dot = shown.lastIndexOf('.');
            if (dot > 0 && dot < shown.length() - 1) {
                ext = shown.substring(dot + 1).toLowerCase(Locale.ROOT);
            }
            if (!StringUtils.hasText(ext)) {
                ext = "xlsx";
                if (!shown.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
                    shown = shown + ".xlsx";
                }
            }
            String uploadName = "order-" + System.currentTimeMillis() + "." + ext;
            String mediaId = uploadMedia(token, file, uploadName);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("robotCode", cred.clientId().trim());
            body.put("openConversationId", openConversationId.trim());
            body.put("msgKey", "sampleFile");
            ObjectNode param = objectMapper.createObjectNode();
            param.put("mediaId", mediaId);
            param.put("fileName", shown);
            param.put("fileType", ext);
            body.put("msgParam", objectMapper.writeValueAsString(param));
            apiPost(token, "https://api.dingtalk.com/v1.0/robot/groupMessages/send", body);
            return NoticeCall.ok(false);
        } catch (BusinessException ex) {
            return NoticeCall.fail(ex.getMessage());
        } catch (Exception ex) {
            return NoticeCall.fail("机器人发群文件失败：" + ex.getMessage());
        }
    }

    /** 群图片：聊天里直接展示。photoURL 必须公网可访问。 */
    public NoticeCall sendRobotGroupImage(String openConversationId, String photoUrl) {
        if (!ready()) {
            return NoticeCall.fail("钉钉未配置");
        }
        if (!StringUtils.hasText(openConversationId)) {
            return NoticeCall.fail("缺少群 openConversationId");
        }
        if (!StringUtils.hasText(photoUrl) || !photoUrl.trim().startsWith("http")) {
            return NoticeCall.fail("图片地址不是公网链接");
        }
        try {
            DingTalkAppService.Credential cred = credential();
            if (cred == null || !StringUtils.hasText(cred.clientId())) {
                return NoticeCall.fail("钉钉 ClientId 未配置，无法发群图片");
            }
            String token = accessToken(cred);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("robotCode", cred.clientId().trim());
            body.put("openConversationId", openConversationId.trim());
            body.put("msgKey", "sampleImageMsg");
            ObjectNode param = objectMapper.createObjectNode();
            param.put("photoURL", photoUrl.trim());
            body.put("msgParam", objectMapper.writeValueAsString(param));
            apiPost(token, "https://api.dingtalk.com/v1.0/robot/groupMessages/send", body);
            return NoticeCall.ok(false);
        } catch (BusinessException ex) {
            return NoticeCall.fail(ex.getMessage());
        } catch (Exception ex) {
            return NoticeCall.fail("机器人发群图片失败：" + ex.getMessage());
        }
    }

    /**
     * 小灵通单聊文字。定时任务没有会话上下文，固定用主应用，不跟发货单或 ERP 助手走。
     */
    public NoticeCall sendRobotPrivateText(String staffId, String text) {
        if (!ready()) {
            return NoticeCall.fail("钉钉未配置");
        }
        if (!StringUtils.hasText(staffId)) {
            return NoticeCall.fail("缺少单聊用户");
        }
        if (!StringUtils.hasText(text)) {
            return NoticeCall.fail("消息是空的");
        }
        try {
            DingTalkAppService.Credential cred = credential();
            if (cred == null || !StringUtils.hasText(cred.clientId())) {
                return NoticeCall.fail("钉钉 ClientId 未配置，无法发单聊");
            }
            String token = accessToken(cred);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("robotCode", cred.clientId().trim());
            body.putArray("userIds").add(staffId.trim());
            body.put("msgKey", "sampleText");
            ObjectNode param = objectMapper.createObjectNode();
            param.put("content", text.trim());
            body.put("msgParam", objectMapper.writeValueAsString(param));
            apiPost(token, "https://api.dingtalk.com/v1.0/robot/oToMessages/batchSend", body);
            return NoticeCall.ok(false);
        } catch (BusinessException ex) {
            return NoticeCall.fail(ex.getMessage());
        } catch (Exception ex) {
            return NoticeCall.fail("机器人发单聊失败：" + ex.getMessage());
        }
    }

    /**
     * 单聊图片消息：聊天里直接展示，不作为附件下载。photoURL 必须公网可访问。
     */
    public NoticeCall sendRobotPrivateImage(String staffId, String photoUrl) {
        if (!ready()) {
            return NoticeCall.fail("钉钉未配置");
        }
        if (!StringUtils.hasText(staffId)) {
            return NoticeCall.fail("缺少单聊用户");
        }
        if (!StringUtils.hasText(photoUrl) || !photoUrl.trim().startsWith("http")) {
            return NoticeCall.fail("图片地址不是公网链接");
        }
        try {
            DingTalkAppService.Credential cred = resolvePrivateFileCredential();
            if (cred == null || !StringUtils.hasText(cred.clientId())) {
                return NoticeCall.fail("钉钉 ClientId 未配置，无法发图片");
            }
            String token = accessToken(cred);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("robotCode", cred.clientId().trim());
            body.putArray("userIds").add(staffId.trim());
            body.put("msgKey", "sampleImageMsg");
            ObjectNode param = objectMapper.createObjectNode();
            param.put("photoURL", photoUrl.trim());
            body.put("msgParam", objectMapper.writeValueAsString(param));
            apiPost(token, "https://api.dingtalk.com/v1.0/robot/oToMessages/batchSend", body);
            return NoticeCall.ok(false);
        } catch (BusinessException ex) {
            return NoticeCall.fail(ex.getMessage());
        } catch (Exception ex) {
            return NoticeCall.fail("机器人发图片失败：" + ex.getMessage());
        }
    }

    /**
     * 单聊文件消息：先 media/upload，再 robot/oToMessages/batchSend（msgKey=sampleFile）。
     */
    public NoticeCall sendRobotPrivateFile(String staffId, Path file, String displayFileName) {
        if (!ready()) {
            return NoticeCall.fail("钉钉未配置");
        }
        if (!StringUtils.hasText(staffId)) {
            return NoticeCall.fail("缺少单聊用户");
        }
        if (file == null || !Files.isRegularFile(file)) {
            return NoticeCall.fail("文件不存在");
        }
        try {
            DingTalkAppService.Credential cred = resolvePrivateFileCredential();
            if (cred == null || !StringUtils.hasText(cred.clientId())) {
                return NoticeCall.fail("钉钉 ClientId 未配置，无法发单聊文件");
            }
            String token = accessToken(cred);
            String shown = StringUtils.hasText(displayFileName) ? displayFileName.trim() : file.getFileName().toString();
            String ext = "";
            int dot = shown.lastIndexOf('.');
            if (dot > 0 && dot < shown.length() - 1) {
                ext = shown.substring(dot + 1).toLowerCase(Locale.ROOT);
            }
            if (!StringUtils.hasText(ext)) {
                ext = "xlsx";
                if (!shown.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
                    shown = shown + ".xlsx";
                }
            }
            String uploadName = "order-" + System.currentTimeMillis() + "." + ext;
            String mediaId = uploadMedia(token, file, uploadName);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("robotCode", cred.clientId().trim());
            body.putArray("userIds").add(staffId.trim());
            body.put("msgKey", "sampleFile");
            ObjectNode param = objectMapper.createObjectNode();
            param.put("mediaId", mediaId);
            param.put("fileName", shown);
            param.put("fileType", ext);
            body.put("msgParam", objectMapper.writeValueAsString(param));
            apiPost(token, "https://api.dingtalk.com/v1.0/robot/oToMessages/batchSend", body);
            return NoticeCall.ok(false);
        } catch (BusinessException ex) {
            return NoticeCall.fail(ex.getMessage());
        } catch (Exception ex) {
            return NoticeCall.fail("机器人发单聊文件失败：" + ex.getMessage());
        }
    }

    /**
     * 单聊发文件按当前机器人身份选凭证：SHIP / ERP / 主应用（小灵通）。
     * 时段调度需先 {@link RobotCallContext#set} 对应 ClientId。
     */
    private DingTalkAppService.Credential resolvePrivateFileCredential() {
        String code = RobotCallContext.get();
        if (orderShipRobotService.isShipRobot(code) || orderShipRobotService.currentIsShipRobot()) {
            DingTalkAppService.Credential ship = orderShipRobotService.credential();
            if (ship == null) {
                throw new BusinessException("生成发货单机器人未配置密钥，无法发送发货单");
            }
            return ship;
        }
        if (orderErpRobotService != null
                && (orderErpRobotService.isErpRobot(code) || orderErpRobotService.currentIsErpRobot())) {
            DingTalkAppService.Credential erp = orderErpRobotService.credential();
            if (erp == null) {
                throw new BusinessException("ERP订单助手未配置密钥，无法发送文件");
            }
            return erp;
        }
        return credential();
    }

    private String findFreshGroupSessionWebhook(String openConversationId) {
        try {
            return jdbc.query("""
                    SELECT session_webhook FROM robot_group_profile
                    WHERE open_conversation_id = ? AND is_active = 1
                      AND session_webhook IS NOT NULL AND TRIM(session_webhook) <> ''
                      AND session_webhook_expire_at IS NOT NULL
                      AND session_webhook_expire_at > DATE_ADD(NOW(), INTERVAL 1 MINUTE)
                    LIMIT 1
                    """, rs -> rs.next() ? rs.getString(1) : null, openConversationId);
        } catch (Exception ex) {
            log.warn("load group sessionWebhook failed: {}", ex.getMessage());
            return null;
        }
    }

    private void postRobotSessionWebhook(String webhook, ObjectNode body) throws Exception {
        byte[] payload = objectMapper.writeValueAsBytes(body);
        HttpRequest request = HttpRequest.newBuilder(URI.create(webhook.trim()))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
        HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() >= 300) {
            throw new BusinessException("sessionWebhook HTTP " + response.statusCode()
                    + ": " + abbreviate(response.body(), 180));
        }
        // 钉钉 webhook 常返回 {"errcode":0}；非 0 视为失败
        if (StringUtils.hasText(response.body()) && response.body().contains("errcode")) {
            try {
                JsonNode json = objectMapper.readTree(response.body());
                int err = json.path("errcode").asInt(0);
                if (err != 0) {
                    throw new BusinessException("sessionWebhook errcode=" + err + " " + json.path("errmsg").asText(""));
                }
            } catch (BusinessException ex) {
                throw ex;
            } catch (Exception ignored) {
                // ignore parse
            }
        }
    }

    private static String firstAtLabel(List<String> atLabels) {
        if (atLabels == null) {
            return "";
        }
        for (String s : atLabels) {
            if (StringUtils.hasText(s)) {
                return s.trim();
            }
        }
        return "";
    }

    private static boolean looksLikeNumericId(String s) {
        return s != null && s.trim().matches("\\d{5,}");
    }

    private static String abbreviate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    /**
     * 将本地简历上传到<strong>企业钉盘</strong>，供日程描述挂载并永久授权面试官。
     * <p>优先 {@code dingtalk.resume-space-id}；否则自动选用企业盘 org space。
     * <p>上传走 Storage 接口（{@code Storage.UploadInfo.Read} / {@code Storage.File.Write}），
     * 不再使用已下线的 Drive.UploadInfo.Read。
     * <p><b>禁止</b>回退 APP 存储空间：官方临时授权最长 3600 秒，约 1 小时后面试官会「无权限」打开简历。
     */
    public DriveFile uploadResumeToDrive(String ownerUnionId, Path file, String fileName) {
        if (!ready()) {
            throw new BusinessException("钉钉未配置。请到「系统管理 → 钉钉应用配置」填写并启用");
        }
        if (!StringUtils.hasText(ownerUnionId)) {
            throw new BusinessException("没有钉钉 unionId，不能上传简历到钉盘");
        }
        if (file == null || !Files.isRegularFile(file)) {
            throw new BusinessException("候选人简历文件不可用，无法上传到钉盘");
        }
        try {
            long size = Files.size(file);
            if (size <= 0) {
                throw new BusinessException("简历文件为空，无法上传到钉盘");
            }
            if (size > 100L * 1024 * 1024) {
                throw new BusinessException("简历超过 100MB，钉盘上传失败");
            }
            String token = accessToken();
            String name = sanitizeDriveFileName(fileName, file);
            String md5 = md5Hex(file);
            String unionId = ownerUnionId.trim();
            String configured = dingTalkAppService.resumeSpaceId();
            if (StringUtils.hasText(configured)) {
                DriveFile viaConfig = uploadResumeViaStorageApi(token, configured.trim(), unionId, name, size, md5, file);
                return viaConfig.withAppSpace(false);
            }
            String orgSpaceId = resolveOrgDriveSpaceId(token, unionId);
            if (!StringUtils.hasText(orgSpaceId)) {
                throw new BusinessException(
                        "未找到企业钉盘空间，无法挂载面试简历。请在配置中设置 dingtalk.resume-space-id，"
                                + "或为应用开通企业盘并确保组织下存在可用空间（禁止使用 APP 临时空间，授权仅 1 小时）");
            }
            try {
                DriveFile viaOrg = uploadResumeViaStorageApi(token, orgSpaceId, unionId, name, size, md5, file);
                return viaOrg.withAppSpace(false);
            } catch (BusinessException ex) {
                throw new BusinessException(
                        "企业钉盘上传简历失败：" + ex.getMessage()
                                + "。请确认已开通 Storage.UploadInfo.Read、Storage.File.Write，"
                                + "且操作人对该企业盘有上传权（禁止回退 APP 空间）");
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException("上传简历到钉盘失败：" + ex.getMessage());
        }
    }

    /** 企业盘 org 空间列表（供配置页选择 / 自动绑定）。maxResults 为钉钉必填参数。 */
    public List<com.base.admin.domain.vo.DingTalkDriveSpaceVO> listOrgDriveSpaces(String unionId) {
        if (!StringUtils.hasText(unionId)) {
            return List.of();
        }
        try {
            String token = accessToken();
            String encodedUnionId = encode(unionId.trim());
            List<com.base.admin.domain.vo.DingTalkDriveSpaceVO> list = new ArrayList<>();
            String nextToken = null;
            for (int page = 0; page < 20; page++) {
                StringBuilder url = new StringBuilder("https://api.dingtalk.com/v1.0/drive/spaces?spaceType=org&unionId=")
                        .append(encodedUnionId)
                        .append("&maxResults=50");
                if (StringUtils.hasText(nextToken)) {
                    url.append("&nextToken=").append(encode(nextToken));
                }
                JsonNode json = apiGet(token, url.toString());
                JsonNode spaces = json.path("spaces");
                if (!spaces.isArray() || spaces.isEmpty()) {
                    spaces = json.path("value");
                }
                if (spaces.isArray()) {
                    for (JsonNode space : spaces) {
                        String id = firstText(space, "spaceId", "id");
                        if (!StringUtils.hasText(id)) {
                            continue;
                        }
                        String spaceName = firstText(space, "spaceName", "name");
                        com.base.admin.domain.vo.DingTalkDriveSpaceVO vo = new com.base.admin.domain.vo.DingTalkDriveSpaceVO();
                        vo.setSpaceId(id);
                        vo.setSpaceName(StringUtils.hasText(spaceName) ? spaceName : id);
                        String lower = spaceName.toLowerCase(Locale.ROOT);
                        boolean preferred = !spaceName.contains("全员")
                                && (DingTalkAppService.isResumeSpaceName(spaceName, DingTalkAppService.DEFAULT_RESUME_SPACE_NAME)
                                        || spaceName.contains("简历")
                                        || lower.contains("hr")
                                        || spaceName.contains("招聘"));
                        vo.setPreferred(preferred);
                        list.add(vo);
                    }
                }
                nextToken = firstText(json, "nextToken");
                if (!StringUtils.hasText(nextToken)) {
                    break;
                }
            }
            return list;
        } catch (Exception ex) {
            log.warn("list org drive spaces failed: {}", ex.getMessage());
            throw new BusinessException("拉取企业钉盘空间失败：" + ex.getMessage());
        }
    }

    /** 企业盘 org 空间：可给面试官永久「可查看/下载」，避免 APP 空间 1 小时临时授权过期。 */
    private String resolveOrgDriveSpaceId(String token, String unionId) {
        try {
            List<com.base.admin.domain.vo.DingTalkDriveSpaceVO> spaces = listOrgDriveSpaces(unionId);
            return DingTalkAppService.pickPreferredSpaceId(spaces);
        } catch (Exception ex) {
            log.warn("list org drive spaces failed: {}", ex.getMessage());
            return "";
        }
    }

    /**
     * 新建企业共享盘（org）。需 Drive.Space.Write；若企业禁止新建会返回 addSpace.forbiden。
     *
     * @see <a href="https://open.dingtalk.com/document/orgapp/new-space">新建空间</a>
     */
    public com.base.admin.domain.vo.DingTalkDriveSpaceVO createOrgDriveSpace(String unionId, String spaceName) {
        if (!StringUtils.hasText(unionId)) {
            throw new BusinessException("创建企业盘需要操作人的钉钉 unionId");
        }
        String name = StringUtils.hasText(spaceName) ? spaceName.trim() : DingTalkAppService.DEFAULT_RESUME_SPACE_NAME;
        try {
            String token = accessToken();
            ObjectNode body = objectMapper.createObjectNode();
            body.put("name", name);
            body.put("unionId", unionId.trim());
            JsonNode json = apiPost(token, "https://api.dingtalk.com/v1.0/drive/spaces", body);
            String spaceId = firstText(json, "spaceId", "id");
            if (!StringUtils.hasText(spaceId)) {
                JsonNode space = json.path("space");
                spaceId = firstText(space, "spaceId", "id");
            }
            if (!StringUtils.hasText(spaceId)) {
                throw new BusinessException("创建企业盘未返回 spaceId：" + cut(json.toString(), 180));
            }
            String returnedName = firstText(json, "spaceName", "name");
            com.base.admin.domain.vo.DingTalkDriveSpaceVO vo = new com.base.admin.domain.vo.DingTalkDriveSpaceVO();
            vo.setSpaceId(spaceId);
            vo.setSpaceName(StringUtils.hasText(returnedName) ? returnedName : name);
            vo.setPreferred(true);
            log.info("created org drive space id={} name={} unionId={}", spaceId, vo.getSpaceName(), unionId);
            return vo;
        } catch (BusinessException ex) {
            String msg = ex.getMessage() == null ? "" : ex.getMessage();
            if (msg.contains("addSpace.forbiden") || msg.contains("forbiden") || msg.contains("forbidden")) {
                throw new BusinessException("企业已禁止新建共享盘，请让管理员在钉钉里手动建空间，或关闭「禁止新建共享空间」后重试");
            }
            if (msg.contains("no.priviledge") || msg.contains("no privilege") || msg.contains("403")) {
                throw new BusinessException(msg + "；请确认应用已开通并授权 Drive.Space.Write");
            }
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException("创建企业钉盘失败：" + ex.getMessage());
        }
    }

    /**
     * 给企业<strong>全员</strong>开通该企业盘根目录的上传/编辑权（EDITOR）。
     * Storage：members.type=ORG；失败再试旧 Drive 权限接口。需 Storage.Permission.Write。
     */
    public void grantOrgSpaceEditorToEntireOrg(String spaceId, String operatorUnionId, String corpId) {
        if (!StringUtils.hasText(spaceId) || !StringUtils.hasText(operatorUnionId) || !StringUtils.hasText(corpId)) {
            throw new BusinessException("给全员开通企业盘权限失败：缺少 spaceId / unionId / corpId");
        }
        String token;
        try {
            token = accessToken();
        } catch (Exception ex) {
            throw new BusinessException("给全员开通企业盘权限失败：" + ex.getMessage());
        }
        List<String> errors = new ArrayList<>();
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("roleId", "EDITOR");
            ArrayNode members = body.putArray("members");
            ObjectNode m = members.addObject();
            m.put("type", "ORG");
            m.put("id", corpId.trim());
            m.put("corpId", corpId.trim());
            apiPost(token, "https://api.dingtalk.com/v1.0/storage/spaces/" + encode(spaceId.trim())
                    + "/dentries/0/permissions?unionId=" + encode(operatorUnionId.trim()), body);
            log.info("granted ORG EDITOR on spaceId={} corpId={}", spaceId, corpId);
            return;
        } catch (Exception ex) {
            errors.add("storage:" + ex.getMessage());
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("role", "editor");
            body.put("unionId", operatorUnionId.trim());
            ArrayNode members = body.putArray("members");
            ObjectNode m = members.addObject();
            m.put("corpId", corpId.trim());
            m.put("memberType", "org");
            m.put("memberId", corpId.trim());
            apiPost(token, "https://api.dingtalk.com/v1.0/drive/spaces/" + encode(spaceId.trim())
                    + "/files/0/permissions", body);
            log.info("granted Drive org editor on spaceId={} corpId={}", spaceId, corpId);
            return;
        } catch (Exception ex) {
            errors.add("drive:" + ex.getMessage());
        }
        throw new BusinessException("企业盘已创建/找到，但给全员开通上传权失败：" + String.join("；", errors)
                + "。请确认已开通 Storage.Permission.Write，或在钉钉里手动给「HR-简历」盘加全员可编辑");
    }

    /**
     * 获取/创建应用存储空间：POST /v1.0/storage/spaces?unionId=…（ownerType=APP）。
     * 相同 scene+sceneId 已存在时钉钉直接返回原空间。
     */
    private String resolveOrCreateAppStorageSpace(String token, String unionId) throws Exception {
        ObjectNode body = objectMapper.createObjectNode();
        ObjectNode option = body.putObject("option");
        option.put("name", "HR简历");
        option.put("ownerType", "APP");
        option.put("scene", "hrresume");
        option.put("sceneId", "default");
        ObjectNode capabilities = option.putObject("capabilities");
        capabilities.put("canSearch", true);
        capabilities.put("canRename", false);
        capabilities.put("canRecordRecentFile", false);
        JsonNode json = apiPost(token, "https://api.dingtalk.com/v1.0/storage/spaces?unionId=" + encode(unionId), body);
        JsonNode space = json.path("space");
        String spaceId = firstText(space, "id", "spaceId");
        if (!StringUtils.hasText(spaceId)) {
            spaceId = firstText(json, "id", "spaceId");
        }
        if (!StringUtils.hasText(spaceId)) {
            throw new BusinessException("获取应用存储空间失败（请开通 Storage.Space.Write）："
                    + cut(json.toString(), 180));
        }
        return spaceId;
    }

    /**
     * APP 存储空间：给操作人授予根目录临时编辑权（最长 3600 秒）。
     * 官方说明：APP 空间任何人操作都需先授权；仅开通 Storage.UploadInfo.Read 不够。
     */
    private void grantAppSpaceOperatorAccess(String token, String spaceId, String unionId) throws Exception {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("roleId", "MANAGER");
        ObjectNode option = body.putObject("option");
        option.put("duration", 3600);
        ArrayNode members = body.putArray("members");
        ObjectNode member = members.addObject();
        member.put("type", "USER");
        member.put("id", unionId);
        String corpId = dingTalkAppService.corpId();
        if (StringUtils.hasText(corpId)) {
            member.put("corpId", corpId);
        }
        try {
            apiPost(token, "https://api.dingtalk.com/v1.0/storage/spaces/" + encode(spaceId)
                    + "/dentries/0/permissions?unionId=" + encode(unionId), body);
        } catch (BusinessException ex) {
            String msg = ex.getMessage() == null ? "" : ex.getMessage();
            if (msg.contains("403") || msg.contains("permissionDenied") || msg.contains("no privilege")) {
                throw new BusinessException(msg + "；APP 空间授权失败，请同时开通 Storage.Permission.Write"
                        + "（上传前需给操作人临时授权，仅开通 UploadInfo.Read 不够）");
            }
            throw ex;
        }
    }

    /**
     * 企业盘 / 已配置 spaceId：走 Storage 上传（uploadInfos/query → OSS → commit）。
     * 需 Storage.UploadInfo.Read + Storage.File.Write；旧 Drive.UploadInfo.Read 已下线。
     */
    private DriveFile uploadResumeViaStorageApi(String token, String spaceId, String unionId, String name,
                                                long size, String md5, Path file) throws Exception {
        JsonNode uploadInfo = getStorageUploadInfo(token, spaceId, unionId, name, size, md5);
        String uploadKey = uploadInfo.path("uploadKey").asText("");
        if (!StringUtils.hasText(uploadKey)) {
            throw new BusinessException("钉盘上传未返回 uploadKey（请开通 Storage.UploadInfo.Read）："
                    + cut(uploadInfo.toString(), 180));
        }
        putStorageFileBytes(file, uploadInfo);
        JsonNode committed = commitStorageFile(token, spaceId, unionId, name, uploadKey, size);
        JsonNode dentry = committed.path("dentry");
        if (!dentry.isObject() || dentry.isMissingNode()) {
            dentry = committed;
        }
        String fileId = firstText(dentry, "id", "fileId");
        String savedName = firstText(dentry, "name", "fileName");
        if (!StringUtils.hasText(savedName)) {
            savedName = name;
        }
        String uuid = firstText(dentry, "uuid", "dentryUuid");
        if (!StringUtils.hasText(fileId)) {
            throw new BusinessException("钉盘提交文件未返回 fileId：" + cut(committed.toString(), 180));
        }
        String previewUrl = resolveDentryPreviewUrl(token, spaceId, fileId, unionId);
        String openUrl = StringUtils.hasText(previewUrl) ? previewUrl : buildDriveOpenUrl(spaceId, fileId, savedName);
        return new DriveFile(spaceId, fileId, savedName, openUrl, uuid, previewUrl);
    }

    /**
     * 获取钉盘文件 HTTPS 预览链接（PC/手机都可点开）。
     * 需 Storage.File.Read；失败时返回空，调用方回退 dingtalk://。
     */
    private String resolveDentryPreviewUrl(String token, String spaceId, String dentryId, String unionId) {
        if (!StringUtils.hasText(spaceId) || !StringUtils.hasText(dentryId) || !StringUtils.hasText(unionId)) {
            return "";
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            ObjectNode option = body.putObject("option");
            option.put("type", "PREVIEW");
            option.put("checkLogin", true);
            option.put("waterMark", false);
            JsonNode json = apiPost(token, "https://api.dingtalk.com/v1.0/storage/spaces/" + encode(spaceId)
                    + "/dentries/" + encode(dentryId) + "/openInfos/query?unionId=" + encode(unionId), body);
            String url = firstText(json, "url");
            return StringUtils.hasText(url) && url.startsWith("http") ? url.trim() : "";
        } catch (Exception ex) {
            log.warn("resolve dentry preview url failed spaceId={} dentryId={}: {}", spaceId, dentryId, ex.getMessage());
            return "";
        }
    }

    /**
     * 日程描述：同时写 plain description + richTextDescription（HTML）。
     * PC 端对 description 里的 dingtalk:// 基本不可点；HTTPS + HTML a 标签才能打开。
     * @param richTextHtml 若传入则直接使用（用于简历卡片）；否则由 plain 自动转 HTML。
     */
    private void applyEventDescription(ObjectNode body, String description, String richTextHtml) {
        String plain = description == null ? "" : description.trim();
        body.put("description", plain);
        String rich = StringUtils.hasText(richTextHtml) ? richTextHtml.trim() : "";
        if (!StringUtils.hasText(rich) && StringUtils.hasText(plain)) {
            rich = toCalendarRichTextHtml(plain);
        }
        if (!StringUtils.hasText(rich)) {
            return;
        }
        ObjectNode richNode = body.putObject("richTextDescription");
        richNode.put("text", rich);
    }

    /**
     * 简历链接卡片（放在描述第一行）+ 正文。
     * 卡片标题用简历文件名，href 用 HTTPS 预览链接；富文本里做成灰底圆角块，接近附件卡片观感。
     */
    public static String buildResumeLinkCardRichText(String cardTitle, String cardUrl, String bodyPlain) {
        String title = StringUtils.hasText(cardTitle) ? cardTitle.trim() : "简历";
        String url = StringUtils.hasText(cardUrl) ? cardUrl.trim() : "";
        StringBuilder html = new StringBuilder();
        html.append("<div class=\"__aliyun_email_body_block\">");
        if (StringUtils.hasText(url) && url.startsWith("http")) {
            html.append("<div style=\"clear:both;margin:0 0 12px 0;padding:12px 14px;")
                    .append("background:#F7F8FA;border:1px solid #E5E6EB;border-radius:8px;\">")
                    .append("<div style=\"font-size:12px;color:#86909C;margin-bottom:4px;\">附件 · 简历</div>")
                    .append("<a href=\"").append(escapeHtml(url)).append("\" ")
                    .append("style=\"color:#1677FF;text-decoration:none;font-size:14px;font-weight:600;\">")
                    .append(escapeHtml(title)).append("</a>")
                    .append("<div style=\"margin-top:6px;font-size:12px;color:#86909C;\">点击打开</div>")
                    .append("</div>");
        } else {
            html.append("<div style=\"clear:both;margin:0 0 12px 0;padding:12px 14px;")
                    .append("background:#F7F8FA;border:1px solid #E5E6EB;border-radius:8px;\">")
                    .append("<div style=\"font-size:14px;font-weight:600;color:#1D2129;\">")
                    .append(escapeHtml(title)).append("</div>")
                    .append("</div>");
        }
        if (StringUtils.hasText(bodyPlain)) {
            for (String line : bodyPlain.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
                html.append("<div style=\"clear:both;\">");
                html.append(linkifyAndEscape(line));
                html.append("</div>");
            }
        }
        html.append("</div>");
        return html.toString();
    }

    /** 把纯文本描述转成日程富文本 HTML；自动把 http(s) 链接变成可点击 a 标签。 */
    static String toCalendarRichTextHtml(String plain) {
        String[] lines = plain.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        StringBuilder html = new StringBuilder();
        html.append("<div class=\"__aliyun_email_body_block\">");
        for (String line : lines) {
            html.append("<div style=\"clear:both;\">");
            html.append(linkifyAndEscape(line));
            html.append("</div>");
        }
        html.append("</div>");
        return html.toString();
    }

    private static String linkifyAndEscape(String line) {
        if (line == null || line.isEmpty()) {
            return "<br/>";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(https?://\\S+)")
                .matcher(line);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            out.append(escapeHtml(line.substring(last, m.start())));
            String url = m.group(1);
            while (url.endsWith("）") || url.endsWith(")") || url.endsWith("。") || url.endsWith(",") || url.endsWith("，")) {
                url = url.substring(0, url.length() - 1);
            }
            out.append("<a href=\"").append(escapeHtml(url)).append("\">").append(escapeHtml(url)).append("</a>");
            last = m.start() + url.length();
            if (last < m.end()) {
                out.append(escapeHtml(line.substring(last, m.end())));
                last = m.end();
            }
        }
        out.append(escapeHtml(line.substring(last)));
        return out.toString();
    }

    private static String escapeHtml(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        return raw.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    /**
     * 给面试官/抄送人授予钉盘文件「可查看/下载」权限（仅企业盘，永久 viewer）。
     * memberId 为钉钉员工 userid（staffId）+ corpId。
     * <p>拒绝 APP 空间：其授权最长 3600 秒，约 1 小时后必现「无权限」。
     *
     * @return true 表示至少一种授权接口成功
     */
    public boolean grantDriveFileViewer(String ownerUnionId, DriveFile driveFile, List<String> staffIds) {
        if (driveFile == null || !StringUtils.hasText(ownerUnionId) || staffIds == null || staffIds.isEmpty()) {
            return false;
        }
        if (driveFile.appSpace()) {
            log.warn("grantDriveFileViewer refused: APP space grant expires in 3600s spaceId={} fileId={}",
                    driveFile.spaceId(), driveFile.fileId());
            return false;
        }
        String corpId = dingTalkAppService.corpId();
        if (!StringUtils.hasText(corpId)) {
            log.warn("grantDriveFileViewer skipped: corpId empty");
            return false;
        }
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String id : staffIds) {
            if (StringUtils.hasText(id)) {
                ids.add(id.trim());
            }
        }
        if (ids.isEmpty()) {
            return false;
        }
        String token;
        try {
            token = accessToken();
        } catch (Exception ex) {
            log.warn("grantDriveFileViewer token failed: {}", ex.getMessage());
            return false;
        }
        List<String> errors = new ArrayList<>();
        // 1) Storage v2（需 dentryUuid）— 企业盘永久授权，不传 duration
        if (StringUtils.hasText(driveFile.uuid())) {
            try {
                ObjectNode body = objectMapper.createObjectNode();
                body.put("roleId", "DOWNLOADER");
                ArrayNode members = body.putArray("members");
                for (String staffId : ids) {
                    ObjectNode m = members.addObject();
                    m.put("type", "USER");
                    m.put("id", staffId);
                    m.put("corpId", corpId);
                }
                apiPost(token, "https://api.dingtalk.com/v2.0/storage/spaces/dentries/"
                        + encode(driveFile.uuid()) + "/permissions?unionId=" + encode(ownerUnionId.trim()), body);
                return true;
            } catch (Exception ex) {
                errors.add("storage-v2:" + ex.getMessage());
            }
        }
        // 2) Storage v1：spaceId + dentryId（fileId）
        if (StringUtils.hasText(driveFile.spaceId()) && StringUtils.hasText(driveFile.fileId())) {
            try {
                ObjectNode body = objectMapper.createObjectNode();
                body.put("roleId", "DOWNLOADER");
                ArrayNode members = body.putArray("members");
                for (String staffId : ids) {
                    ObjectNode m = members.addObject();
                    m.put("type", "USER");
                    m.put("id", staffId);
                    m.put("corpId", corpId);
                }
                apiPost(token, "https://api.dingtalk.com/v1.0/storage/spaces/" + encode(driveFile.spaceId())
                        + "/dentries/" + encode(driveFile.fileId())
                        + "/permissions?unionId=" + encode(ownerUnionId.trim()), body);
                return true;
            } catch (Exception ex) {
                errors.add("storage-v1:" + ex.getMessage());
            }
        }
        // 3) 企业盘 Drive 权限（永久 viewer）
        if (StringUtils.hasText(driveFile.spaceId()) && StringUtils.hasText(driveFile.fileId())) {
            try {
                ObjectNode body = objectMapper.createObjectNode();
                body.put("role", "viewer");
                body.put("unionId", ownerUnionId.trim());
                ArrayNode members = body.putArray("members");
                for (String staffId : ids) {
                    ObjectNode m = members.addObject();
                    m.put("corpId", corpId);
                    m.put("memberType", "user");
                    m.put("memberId", staffId);
                }
                apiPost(token, "https://api.dingtalk.com/v1.0/drive/spaces/" + encode(driveFile.spaceId())
                        + "/files/" + encode(driveFile.fileId()) + "/permissions", body);
                return true;
            } catch (Exception ex) {
                errors.add("drive:" + ex.getMessage());
            }
        }
        log.warn("grantDriveFileViewer failed spaceId={} fileId={} uuid={} staffs={} errors={}",
                driveFile.spaceId(), driveFile.fileId(), driveFile.uuid(), ids, errors);
        return false;
    }

    public CalendarCall deleteEvent(String unionId, String eventId) {
        if (!ready()) {
            return CalendarCall.fail("钉钉未配置。请到「系统管理 → 钉钉应用配置」填写并启用");
        }
        try {
            String token = accessToken();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.dingtalk.com/v1.0/calendar/users/" + encode(unionId)
                            + "/calendars/primary/events/" + encode(eventId) + "?pushNotification=true"))
                    .timeout(Duration.ofSeconds(15))
                    .header("x-acs-dingtalk-access-token", token)
                    .DELETE()
                    .build();
            HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                return CalendarCall.fail("钉钉取消日程失败：" + response.body(), response.body());
            }
            return CalendarCall.ok(eventId, response.body().isBlank() ? "{\"deleted\":true}" : response.body());
        } catch (Exception ex) {
            return CalendarCall.fail("钉钉取消日程失败：" + ex.getMessage());
        }
    }

    /** 更新主日历事件（主题/时间/地点/描述/参与人） */
    public CalendarCall updateEvent(String ownerUnionId, String eventId, String title, String description,
                                    LocalDateTime start, int durationMin, String location,
                                    List<String> attendeeUnionIds, boolean onlineMeeting) {
        if (!ready()) {
            return CalendarCall.fail("钉钉未配置。请到「系统管理 → 钉钉应用配置」填写并启用");
        }
        if (!StringUtils.hasText(ownerUnionId) || !StringUtils.hasText(eventId)) {
            return CalendarCall.fail("缺少 unionId 或日程 ID，不能更新");
        }
        try {
            String token = accessToken();
            ObjectNode body = objectMapper.createObjectNode();
            body.put("id", eventId);
            body.put("summary", title);
            applyEventDescription(body, description, null);
            body.put("isAllDay", false);
            body.set("start", timeNode(start));
            body.set("end", timeNode(start.plusMinutes(Math.max(durationMin, 15))));
            ObjectNode place = objectMapper.createObjectNode();
            place.put("displayName", StringUtils.hasText(location) ? location.trim() : "");
            body.set("location", place);
            ArrayNode attendees = body.putArray("attendees");
            java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
            ids.add(ownerUnionId.trim());
            if (attendeeUnionIds != null) {
                for (String id : attendeeUnionIds) {
                    if (StringUtils.hasText(id)) {
                        ids.add(id.trim());
                    }
                }
            }
            for (String id : ids) {
                ObjectNode attendee = objectMapper.createObjectNode();
                attendee.put("id", id);
                attendees.add(attendee);
            }
            ObjectNode extra = objectMapper.createObjectNode();
            extra.put("onlineMeetingOpen", onlineMeeting);
            body.set("extra", extra);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.dingtalk.com/v1.0/calendar/users/" + encode(ownerUnionId)
                            + "/calendars/primary/events/" + encode(eventId)))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("x-acs-dingtalk-access-token", token)
                    .PUT(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                return CalendarCall.fail("钉钉更新日程失败：" + response.body(), response.body());
            }
            return CalendarCall.ok(eventId, response.body().isBlank() ? "{\"updated\":true}" : response.body());
        } catch (Exception ex) {
            return CalendarCall.fail("钉钉更新日程失败：" + ex.getMessage());
        }
    }

    public boolean configured() {
        return ready();
    }

    public DingIdentity resolveByMobile(String mobile, String nickname) {
        DingTalkAppService.Credential credential = credential();
        String normalized = normalizeMobile(mobile);
        if (credential == null || !StringUtils.hasText(normalized)) {
            return null;
        }
        try {
            String token = legacyToken(credential);
            // 先走 v2，并优先企业专属账号，避免落到「以前的个人钉钉账号」
            String userId = useridFromV2Mobile(token, normalized);
            if (!StringUtils.hasText(userId)) {
                userId = useridFromLegacyMobile(token, normalized);
            }
            if (StringUtils.hasText(userId)) {
                return identityOf(token, userId);
            }
            List<DingTalkDirectoryUserVO> directory = listDirectory();
            DingTalkDirectoryUserVO exclusiveHit = null;
            DingTalkDirectoryUserVO normalHit = null;
            for (DingTalkDirectoryUserVO row : directory) {
                if (!normalized.equals(normalizeMobile(row.getMobile()))) {
                    continue;
                }
                if (Boolean.TRUE.equals(row.getExclusiveAccount())) {
                    exclusiveHit = row;
                } else if (normalHit == null) {
                    normalHit = row;
                }
            }
            DingTalkDirectoryUserVO hit = exclusiveHit != null ? exclusiveHit : normalHit;
            if (hit != null) {
                if (StringUtils.hasText(hit.getUserid()) && StringUtils.hasText(hit.getUnionId())) {
                    return new DingIdentity(hit.getUserid(), hit.getUnionId());
                }
                if (StringUtils.hasText(hit.getUserid())) {
                    return identityOf(token, hit.getUserid());
                }
            }
            if (StringUtils.hasText(nickname)) {
                String expected = nickname.trim();
                DingTalkDirectoryUserVO named = null;
                int count = 0;
                for (DingTalkDirectoryUserVO row : directory) {
                    if (!expected.equals(row.getName() == null ? "" : row.getName().trim())) {
                        continue;
                    }
                    count++;
                    named = row;
                }
                if (count == 1 && named != null && StringUtils.hasText(named.getMobile())
                        && !normalized.equals(normalizeMobile(named.getMobile()))) {
                    throw new BusinessException("用户资料手机号是「" + normalized + "」，钉钉通讯录里「" + expected
                            + "」的手机号是「" + named.getMobile() + "」。这两个号码不一致");
                }
            }
            throw new BusinessException("系统用户手机号「" + normalized + "」在已读到的钉钉通讯录里没有对应成员");
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException("钉钉查询失败：" + ex.getMessage());
        }
    }

    /** 应用权限范围内能读到的已加入成员。同一个人在多个部门只保留一条。 */
    public List<DingTalkDirectoryUserVO> listDirectory() {
        DingTalkAppService.Credential credential = credential();
        if (credential == null) {
            throw new BusinessException("钉钉未配置。请到「系统管理 → 钉钉应用配置」填写并启用");
        }
        try {
            String token = legacyToken(credential);
            Map<String, DingTalkDirectoryUserVO> people = new LinkedHashMap<>();
            ArrayDeque<Long> queue = new ArrayDeque<>();
            queue.add(1L);
            Set<Long> seen = new HashSet<>();
            boolean listed = false;
            while (!queue.isEmpty() && seen.size() < 300 && people.size() < 5000) {
                long deptId = queue.removeFirst();
                if (!seen.add(deptId)) {
                    continue;
                }
                long cursor = 0;
                for (int page = 0; page < 50; page++) {
                    ObjectNode body = objectMapper.createObjectNode();
                    body.put("dept_id", deptId);
                    body.put("cursor", cursor);
                    body.put("size", 100);
                    body.put("contain_access_limit", true);
                    JsonNode json = postJson("https://oapi.dingtalk.com/topapi/v2/user/list?access_token=" + encode(token), body);
                    int code = dingCode(json);
                    if (code != 0) {
                        if (!listed && seen.size() == 1) {
                            throw new BusinessException("读取钉钉通讯录失败：" + json.path("errmsg").asText(""));
                        }
                        break;
                    }
                    listed = true;
                    JsonNode list = json.path("result").path("list");
                    if (list.isArray()) {
                        for (JsonNode user : list) {
                            String userId = user.path("userid").asText("");
                            if (!StringUtils.hasText(userId) || people.containsKey(userId)) {
                                continue;
                            }
                            DingTalkDirectoryUserVO row = new DingTalkDirectoryUserVO();
                            row.setName(user.path("name").asText(""));
                            row.setMobile(user.path("mobile").asText(""));
                            row.setStateCode(user.path("state_code").asText(""));
                            row.setTelephone(user.path("telephone").asText(""));
                            row.setExclusiveAccount(user.path("exclusive_account").asBoolean(false));
                            row.setHideMobile(user.path("hide_mobile").asBoolean(false));
                            row.setActive(user.path("active").asBoolean(false));
                            row.setUserid(userId);
                            row.setUnionId(user.path("unionid").asText(""));
                            people.put(userId, row);
                        }
                    }
                    if (!json.path("result").path("has_more").asBoolean(false)) {
                        break;
                    }
                    long next = json.path("result").path("next_cursor").asLong(-1);
                    if (next < 0) {
                        break;
                    }
                    cursor = next;
                }
                ObjectNode sub = objectMapper.createObjectNode();
                sub.put("dept_id", deptId);
                JsonNode subs = postJson("https://oapi.dingtalk.com/topapi/v2/department/listsub?access_token=" + encode(token), sub);
                if (dingCode(subs) == 0 && subs.path("result").isArray()) {
                    for (JsonNode dept : subs.path("result")) {
                        long child = dept.path("dept_id").asLong(0);
                        if (child > 0) {
                            queue.add(child);
                        }
                    }
                }
            }
            List<DingTalkDirectoryUserVO> rows = new ArrayList<>(people.values());
            rows.sort(Comparator.comparing(DingTalkDirectoryUserVO::getName, Comparator.nullsLast(String::compareTo)));
            return rows;
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException("读取钉钉通讯录失败：" + ex.getMessage());
        }
    }

    public void testConnection(String clientId, String clientSecret) {
        try {
            accessToken(new DingTalkAppService.Credential(clientId, clientSecret));
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException("连接钉钉失败：" + ex.getMessage());
        }
    }

    /** 用该用户自己的 unionId 查询其在时间范围内的忙闲片段。钉钉只返回忙和暂定，空闲由调用方补齐。 */
    public BusySchedule queryBusy(String unionId, LocalDateTime start, LocalDateTime end) {
        if (!StringUtils.hasText(unionId)) {
            return new BusySchedule(null, "没有钉钉 unionId", List.of());
        }
        try {
            String token = accessToken();
            ObjectNode body = objectMapper.createObjectNode();
            body.putArray("userIds").add(unionId);
            body.put("startTime", start.format(DING_TIME) + "+08:00");
            body.put("endTime", end.format(DING_TIME) + "+08:00");
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.dingtalk.com/v1.0/calendar/users/" + encode(unionId) + "/querySchedule"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("x-acs-dingtalk-access-token", token)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
            JsonNode json = objectMapper.readTree(response.body());
            if (response.statusCode() >= 300) {
                return new BusySchedule(unionId, "查询闲忙失败：" + briefDingError(json, response.body()), List.of());
            }
            JsonNode info = json.path("scheduleInformation");
            if (!info.isArray() || info.isEmpty()) {
                return new BusySchedule(unionId, null, List.of());
            }
            JsonNode mine = null;
            for (JsonNode node : info) {
                if (unionId.equals(node.path("userId").asText(""))) {
                    mine = node;
                    break;
                }
            }
            if (mine == null) {
                mine = info.get(0);
            }
            String error = mine.path("error").asText("");
            List<BusyItem> items = new ArrayList<>();
            for (JsonNode item : mine.path("scheduleItems")) {
                LocalDateTime itemStart = parseDingTime(item.path("start"), false);
                LocalDateTime itemEnd = parseDingTime(item.path("end"), true);
                if (itemStart == null || itemEnd == null || !itemStart.isBefore(itemEnd)) {
                    continue;
                }
                items.add(new BusyItem(item.path("status").asText("BUSY"), itemStart, itemEnd));
            }
            return new BusySchedule(unionId, StringUtils.hasText(error) ? error : null, items);
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            return new BusySchedule(unionId, "查询闲忙失败：" + ex.getMessage(), List.of());
        }
    }

    private static LocalDateTime parseDingTime(JsonNode node, boolean end) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String dateTime = node.path("dateTime").asText("");
        if (StringUtils.hasText(dateTime)) {
            return OffsetDateTime.parse(dateTime).atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDateTime();
        }
        String date = node.path("date").asText("");
        if (!StringUtils.hasText(date)) {
            return null;
        }
        LocalDate day = LocalDate.parse(date);
        // 全天事件：开始为当天 00:00，结束为次日 00:00，才能盖住整日工作时段
        return end ? day.plusDays(1).atStartOfDay() : day.atStartOfDay();
    }

    private boolean ready() {
        return credential() != null;
    }

    private DingTalkAppService.Credential credential() {
        DingTalkAppService.Credential stored = dingTalkAppService.credential();
        if (stored != null) {
            return stored;
        }
        if (properties.isEnabled()
                && StringUtils.hasText(properties.getClientId())
                && StringUtils.hasText(properties.getClientSecret())) {
            return new DingTalkAppService.Credential(properties.getClientId().trim(), properties.getClientSecret().trim());
        }
        return null;
    }

    private String accessToken() throws Exception {
        return accessToken(credential());
    }

    private String accessToken(DingTalkAppService.Credential credential) throws Exception {
        if (credential == null) {
            throw new BusinessException("钉钉未配置。请到「系统管理 → 钉钉应用配置」填写并启用");
        }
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
        HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
        JsonNode json = objectMapper.readTree(response.body());
        String token = json.path("accessToken").asText("");
        if (!StringUtils.hasText(token)) {
            throw new BusinessException("获取钉钉访问凭证失败：" + briefDingError(json, response.body()));
        }
        rememberToken(cacheKey, token, json.path("expireIn").asLong(json.path("expire_in").asLong(7200)));
        return token;
    }

    private String legacyToken(DingTalkAppService.Credential credential) throws Exception {
        String cacheKey = "old:" + credential.clientId();
        CachedToken cached = tokenCache.get(cacheKey);
        if (cached != null && cached.alive()) {
            return cached.token();
        }
        String url = "https://oapi.dingtalk.com/gettoken?appkey=" + encode(credential.clientId())
                + "&appsecret=" + encode(credential.clientSecret());
        HttpRequest request = HttpRequest.newBuilder().uri(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build();
        HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
        JsonNode json = objectMapper.readTree(response.body());
        String token = json.path("access_token").asText("");
        if (!StringUtils.hasText(token)) {
            throw new BusinessException("获取钉钉访问凭证失败：" + briefDingError(json, response.body()));
        }
        rememberToken(cacheKey, token, json.path("expires_in").asLong(json.path("expireIn").asLong(7200)));
        return token;
    }

    private void rememberToken(String cacheKey, String token, long expireSeconds) {
        long live = Math.max(60, expireSeconds - 300);
        tokenCache.put(cacheKey, new CachedToken(token, System.currentTimeMillis() + live * 1000L));
    }

    private <T> HttpResponse<T> dingSend(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws java.io.IOException, InterruptedException {
        openApiGuard.beforeCall(request.uri().toString());
        return httpClient.send(request, handler);
    }

    /** 钉钉通讯录手机号：去掉空格、横线、+86，只留 11 位大陆号码。 */
    static String normalizeMobile(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String digits = raw.replaceAll("\\D", "");
        if (digits.startsWith("86") && digits.length() == 13) {
            digits = digits.substring(2);
        }
        return digits;
    }

    private String useridFromLegacyMobile(String token, String mobile) throws Exception {
        JsonNode byMobile = getJson("https://oapi.dingtalk.com/user/get_by_mobile?access_token="
                + encode(token) + "&mobile=" + encode(mobile));
        if (dingCode(byMobile) != 0) {
            return "";
        }
        return byMobile.path("userid").asText("");
    }

    private String useridFromV2Mobile(String token, String mobile) throws Exception {
        JsonNode byMobile = postForm(
                "https://oapi.dingtalk.com/topapi/v2/user/getbymobile?access_token=" + encode(token),
                "mobile", mobile,
                "support_exclusive_account_search", "true");
        if (dingCode(byMobile) != 0) {
            return "";
        }
        JsonNode result = byMobile.path("result");
        // 同一手机号可能同时有个人受邀账号与企业专属账号：优先专属账号
        String exclusiveId = firstExclusiveUserId(result.path("exclusive_account_userid_list"));
        if (StringUtils.hasText(exclusiveId)) {
            return exclusiveId;
        }
        return result.path("userid").asText("");
    }

    private String firstExclusiveUserId(JsonNode exclusive) {
        if (exclusive == null || exclusive.isMissingNode() || exclusive.isNull()) {
            return "";
        }
        if (exclusive.isArray()) {
            for (JsonNode item : exclusive) {
                if (StringUtils.hasText(item.asText(""))) {
                    return item.asText("");
                }
            }
            return "";
        }
        String raw = exclusive.asText("").trim();
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        if (raw.startsWith("[")) {
            try {
                JsonNode parsed = objectMapper.readTree(raw);
                if (parsed.isArray()) {
                    for (JsonNode item : parsed) {
                        if (StringUtils.hasText(item.asText(""))) {
                            return item.asText("");
                        }
                    }
                }
            } catch (Exception ignored) {
                return "";
            }
            return "";
        }
        return raw;
    }

    private DingIdentity identityOf(String token, String userId) throws Exception {
        ObjectNode get = objectMapper.createObjectNode();
        get.put("userid", userId);
        JsonNode detail = postJson("https://oapi.dingtalk.com/topapi/v2/user/get?access_token=" + encode(token), get);
        assertDingOk(detail, "查询钉钉用户详情失败");
        String unionId = detail.path("result").path("unionid").asText("");
        return StringUtils.hasText(unionId) ? new DingIdentity(userId, unionId) : null;
    }

    /** 用 unionId 换企业内 userid；找不到时返回空串。 */
    public String useridByUnionId(String unionId) {
        DingTalkAppService.Credential credential = credential();
        if (credential == null || !StringUtils.hasText(unionId)) {
            return "";
        }
        try {
            String token = legacyToken(credential);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("unionid", unionId.trim());
            JsonNode json = postJson("https://oapi.dingtalk.com/topapi/user/getbyunionid?access_token=" + encode(token), body);
            if (dingCode(json) != 0) {
                return "";
            }
            return json.path("result").path("userid").asText("");
        } catch (Exception ex) {
            return "";
        }
    }

    /** 遍历部门成员，用通讯录里的手机号匹配被邀请加入的个人账号。 */
    private DingIdentity findInvitedMember(String token, String mobile) throws Exception {
        ArrayDeque<Long> queue = new ArrayDeque<>();
        queue.add(1L);
        Set<Long> seen = new HashSet<>();
        boolean sawMobile = false;
        int scanned = 0;
        while (!queue.isEmpty() && scanned < 5000 && seen.size() < 300) {
            long deptId = queue.removeFirst();
            if (!seen.add(deptId)) {
                continue;
            }
            long cursor = 0;
            for (int page = 0; page < 50; page++) {
                ObjectNode body = objectMapper.createObjectNode();
                body.put("dept_id", deptId);
                body.put("cursor", cursor);
                body.put("size", 100);
                body.put("contain_access_limit", true);
                JsonNode json = postJson("https://oapi.dingtalk.com/topapi/v2/user/list?access_token=" + encode(token), body);
                int code = dingCode(json);
                if (code != 0) {
                    if (scanned == 0 && seen.size() == 1) {
                        throw new BusinessException("读取钉钉通讯录失败：" + json.path("errmsg").asText(""));
                    }
                    break;
                }
                JsonNode list = json.path("result").path("list");
                if (list.isArray()) {
                    for (JsonNode user : list) {
                        scanned++;
                        String theirMobile = normalizeMobile(user.path("mobile").asText(""));
                        if (StringUtils.hasText(theirMobile)) {
                            sawMobile = true;
                        }
                        if (!mobile.equals(theirMobile)) {
                            continue;
                        }
                        String userId = user.path("userid").asText("");
                        String unionId = user.path("unionid").asText("");
                        if (StringUtils.hasText(userId) && StringUtils.hasText(unionId)) {
                            return new DingIdentity(userId, unionId);
                        }
                        if (StringUtils.hasText(userId)) {
                            return identityOf(token, userId);
                        }
                    }
                }
                if (!json.path("result").path("has_more").asBoolean(false)) {
                    break;
                }
                cursor = json.path("result").path("next_cursor").asLong(-1);
                if (cursor < 0) {
                    break;
                }
            }
            ObjectNode sub = objectMapper.createObjectNode();
            sub.put("dept_id", deptId);
            JsonNode subs = postJson("https://oapi.dingtalk.com/topapi/v2/department/listsub?access_token=" + encode(token), sub);
            if (dingCode(subs) == 0 && subs.path("result").isArray()) {
                for (JsonNode dept : subs.path("result")) {
                    long child = dept.path("dept_id").asLong(0);
                    if (child > 0) {
                        queue.add(child);
                    }
                }
            }
        }
        if (scanned > 0 && !sawMobile) {
            throw new BusinessException("通讯录成员已读到，但钉钉没有返回手机号。请给应用开通「企业员工手机号信息」权限。自己注册、被企业邀请的成员无法只靠按号码查询接口");
        }
        return null;
    }

    private ObjectNode markdownMsg(String title, String text) {
        ObjectNode msg = objectMapper.createObjectNode();
        msg.put("msgtype", "markdown");
        ObjectNode markdown = objectMapper.createObjectNode();
        markdown.put("title", title);
        markdown.put("text", text);
        msg.set("markdown", markdown);
        return msg;
    }

    private ObjectNode actionCardMsg(String title, String markdown, String buttonTitle, String buttonUrl) {
        ObjectNode msg = objectMapper.createObjectNode();
        msg.put("msgtype", "action_card");
        ObjectNode card = objectMapper.createObjectNode();
        card.put("title", title == null ? "通知" : title);
        card.put("markdown", markdown == null ? "" : markdown);
        card.put("single_title", StringUtils.hasText(buttonTitle) ? buttonTitle : "打开");
        card.put("single_url", buttonUrl);
        msg.set("action_card", card);
        return msg;
    }

    private ObjectNode fileMsg(String mediaId) {
        ObjectNode msg = objectMapper.createObjectNode();
        msg.put("msgtype", "file");
        ObjectNode file = objectMapper.createObjectNode();
        file.put("media_id", mediaId);
        msg.set("file", file);
        return msg;
    }

    private void sendWorkNotice(String token, Long agentId, String dingUserId, ObjectNode msg) throws Exception {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("agent_id", agentId);
        body.put("userid_list", dingUserId);
        body.put("to_all_user", false);
        body.set("msg", msg);
        JsonNode json = postJson(
                "https://oapi.dingtalk.com/topapi/message/corpconversation/asyncsend_v2?access_token=" + encode(token),
                body);
        assertDingOk(json, "发送钉钉工作通知失败");
    }

    private JsonNode getStorageUploadInfo(String token, String spaceId, String unionId, String fileName,
                                          long fileSize, String md5) throws Exception {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("protocol", "HEADER_SIGNATURE");
        body.put("multipart", false);
        ObjectNode option = body.putObject("option");
        option.put("storageDriver", "DINGTALK");
        ObjectNode preCheck = option.putObject("preCheckParam");
        preCheck.put("md5", md5);
        preCheck.put("size", fileSize);
        preCheck.put("parentId", "0");
        preCheck.put("name", fileName);
        return apiPost(token, "https://api.dingtalk.com/v1.0/storage/spaces/" + encode(spaceId)
                + "/files/uploadInfos/query?unionId=" + encode(unionId), body);
    }

    private void putStorageFileBytes(Path file, JsonNode uploadInfo) throws Exception {
        JsonNode headerInfo = uploadInfo.path("headerSignatureInfo");
        if (!headerInfo.isObject() || headerInfo.isMissingNode()) {
            headerInfo = uploadInfo.path("headerSignatureUploadInfo");
        }
        if (!headerInfo.isObject() || headerInfo.isMissingNode()) {
            throw new BusinessException("钉盘未返回 Header 加签上传信息（需 Storage.UploadInfo.Read）："
                    + cut(uploadInfo.toString(), 180));
        }
        String resourceUrl = "";
        JsonNode urls = headerInfo.path("resourceUrls");
        if (urls.isArray() && !urls.isEmpty()) {
            resourceUrl = urls.get(0).asText("");
        }
        if (!StringUtils.hasText(resourceUrl)) {
            resourceUrl = headerInfo.path("resourceUrl").asText("");
        }
        if (!StringUtils.hasText(resourceUrl)) {
            throw new BusinessException("钉盘上传信息缺少 resourceUrl");
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(resourceUrl))
                .timeout(Duration.ofSeconds(60))
                .PUT(HttpRequest.BodyPublishers.ofFile(file));
        JsonNode headers = headerInfo.path("headers");
        if (headers.isObject()) {
            Iterator<String> names = headers.fieldNames();
            while (names.hasNext()) {
                String key = names.next();
                String value = headers.path(key).asText("");
                if (StringUtils.hasText(key) && StringUtils.hasText(value)) {
                    builder.header(key, value);
                }
            }
        }
        HttpResponse<String> response = dingSend(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 300) {
            throw new BusinessException("钉盘 OSS 上传失败 HTTP " + response.statusCode()
                    + "：" + cut(response.body(), 160));
        }
    }

    private JsonNode commitStorageFile(String token, String spaceId, String unionId, String fileName,
                                       String uploadKey, long fileSize) throws Exception {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("uploadKey", uploadKey);
        body.put("name", fileName);
        body.put("parentId", "0");
        ObjectNode option = body.putObject("option");
        option.put("size", fileSize);
        option.put("conflictStrategy", "AUTO_RENAME");
        return apiPost(token, "https://api.dingtalk.com/v1.0/storage/spaces/" + encode(spaceId)
                + "/files/commit?unionId=" + encode(unionId), body);
    }

    private static String buildDriveOpenUrl(String spaceId, String fileId, String fileName) {
        return "dingtalk://dingtalkclient/action/open_file?spaceId=" + encode(spaceId)
                + "&fileId=" + encode(fileId)
                + "&fileName=" + encode(fileName == null ? "resume" : fileName)
                + "&fileType=file";
    }

    private static String firstText(JsonNode node, String... fields) {
        if (node == null || fields == null) {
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

    private static String sanitizeDriveFileName(String fileName, Path file) {
        String name = StringUtils.hasText(fileName) ? fileName.trim() : file.getFileName().toString();
        name = name.replaceAll("[\\t\\r\\n*\"<>|]", "_").replaceAll("\\s+$", "");
        while (name.endsWith(".")) {
            name = name.substring(0, name.length() - 1);
        }
        if (!StringUtils.hasText(name)) {
            name = "resume.bin";
        }
        if (name.length() > 120) {
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 ? name.substring(dot) : "";
            name = name.substring(0, Math.min(120 - ext.length(), name.length())) + ext;
        }
        return name;
    }

    private static String md5Hex(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] digest = md.digest(Files.readAllBytes(file));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private JsonNode apiGet(String token, String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("x-acs-dingtalk-access-token", token)
                .GET()
                .build();
        HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
        JsonNode json = objectMapper.readTree(response.body() == null || response.body().isBlank() ? "{}" : response.body());
        if (response.statusCode() >= 300) {
            throw new BusinessException(dingHttpFail(response.statusCode(), url, json, response.body()));
        }
        String code = json.path("code").asText("");
        if (StringUtils.hasText(code) && !"0".equals(code)) {
            throw new BusinessException("钉钉接口失败：" + briefDingError(json, response.body())
                    + hintForPrivilege(url, briefDingError(json, response.body())));
        }
        return json;
    }

    private JsonNode apiPost(String token, String url, ObjectNode body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("x-acs-dingtalk-access-token", token)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonNode json = objectMapper.readTree(response.body() == null || response.body().isBlank() ? "{}" : response.body());
        if (response.statusCode() >= 300) {
            throw new BusinessException(dingHttpFail(response.statusCode(), url, json, response.body()));
        }
        String code = json.path("code").asText("");
        if (StringUtils.hasText(code) && !"0".equals(code)) {
            throw new BusinessException("钉钉接口失败：" + briefDingError(json, response.body())
                    + hintForPrivilege(url, briefDingError(json, response.body())));
        }
        return json;
    }

    private static String dingHttpFail(int status, String url, JsonNode json, String raw) {
        String brief = briefDingError(json, raw);
        String path = url == null ? "" : url.replaceFirst("^https://api\\.dingtalk\\.com", "");
        int q = path.indexOf('?');
        if (q > 0) {
            path = path.substring(0, q);
        }
        return "钉钉接口失败 HTTP " + status + "：" + brief
                + (StringUtils.hasText(path) ? "（" + path + "）" : "")
                + hintForPrivilege(url, brief);
    }

    private static String hintForPrivilege(String url, String brief) {
        if (url == null || brief == null) {
            return "";
        }
        String lower = brief.toLowerCase();
        if (!(lower.contains("privilege") || lower.contains("permission") || lower.contains("权限") || lower.contains("forbidden"))) {
            return "";
        }
        if (url.contains("/storage/spaces") && !url.contains("/files/") && !url.contains("/dentries/")) {
            return "；请开通 Storage.Space.Write";
        }
        if (url.contains("openInfos") && url.contains("/storage/")) {
            return "；请开通 Storage.File.Read（获取简历 HTTPS 预览链接，PC 端可点开）";
        }
        if (url.contains("uploadInfos") && url.contains("/storage/")) {
            return "；请确认已开通 Storage.UploadInfo.Read，且操作人对该企业盘有上传权"
                    + "（勿再申请已下线的 Drive.UploadInfo.Read）";
        }
        if (url.contains("/files/commit")) {
            return "；请开通 Storage.File.Write";
        }
        if (url.contains("/permissions")) {
            return "；请开通 Storage.Permission.Write（给面试官永久查看/下载权）";
        }
        if (url.contains("/drive/spaces") && url.contains("uploadInfos")) {
            return "；旧 Drive 上传接口已下线，请改用 Storage 上传（代码已切换）；开通 Storage.UploadInfo.Read 即可";
        }
        if (url.contains("/drive/spaces")) {
            return "；GET /drive/spaces 的 spaceType 仅支持 org；上传请用 Storage 接口（Storage.UploadInfo.Read）";
        }
        return "；请检查钉钉应用权限是否已审批生效";
    }

    private static String cut(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private String uploadMedia(String token, Path file, String fileName) throws Exception {
        if (Files.size(file) > 20L * 1024 * 1024) {
            throw new BusinessException("简历超过 20MB，钉钉不能作为工作通知附件发送");
        }
        String name = StringUtils.hasText(fileName) ? fileName : file.getFileName().toString();
        String boundary = "----DingTalk" + UUID.randomUUID().toString().replace("-", "");
        byte[] fileBytes = Files.readAllBytes(file);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String preamble = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"media\"; filename=\"" + name.replace("\"", "") + "\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        out.write(preamble.getBytes(StandardCharsets.UTF_8));
        out.write(fileBytes);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://oapi.dingtalk.com/media/upload?access_token=" + encode(token) + "&type=file"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()))
                .build();
        HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
        JsonNode json = objectMapper.readTree(response.body());
        assertDingOk(json, "上传简历到钉钉失败");
        String mediaId = json.path("media_id").asText("");
        if (!StringUtils.hasText(mediaId)) {
            throw new BusinessException("钉钉未返回简历 media_id");
        }
        return mediaId;
    }

    private JsonNode postForm(String url, String... pairs) throws Exception {
        StringBuilder form = new StringBuilder();
        for (int i = 0; i < pairs.length; i += 2) {
            if (!form.isEmpty()) {
                form.append('&');
            }
            form.append(URLEncoder.encode(pairs[i], StandardCharsets.UTF_8));
            form.append('=');
            form.append(URLEncoder.encode(pairs[i + 1], StandardCharsets.UTF_8));
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(form.toString()))
                .build();
        HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
        return objectMapper.readTree(response.body());
    }

    private JsonNode getJson(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
        return objectMapper.readTree(response.body());
    }

    private JsonNode postJson(String url, ObjectNode body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
        return objectMapper.readTree(response.body());
    }

    private static int dingCode(JsonNode json) {
        JsonNode code = json.path("errcode");
        if (code.isNumber()) {
            return code.asInt();
        }
        if (code.isTextual()) {
            try {
                return Integer.parseInt(code.asText("").trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static void assertDingOk(JsonNode json, String fallback) {
        int code = dingCode(json);
        if (code == 0) {
            return;
        }
        String message = json.path("errmsg").asText("");
        throw new BusinessException(fallback + (StringUtils.hasText(message) ? "：" + message : ""));
    }

    private static String briefDingError(JsonNode json, String raw) {
        String message = json.path("message").asText("");
        if (!StringUtils.hasText(message)) {
            message = json.path("errmsg").asText("");
        }
        if (!StringUtils.hasText(message)) {
            message = raw == null ? "" : raw;
        }
        message = message.replaceAll("(?i)(appsecret|clientsecret|appSecret)\"?\\s*[:=]\\s*\"?[A-Za-z0-9_\\-]{8,}", "$1=***");
        return message.length() > 180 ? message.substring(0, 180) : message;
    }

    private ObjectNode timeNode(LocalDateTime time) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("dateTime", time.format(DING_TIME) + "+08:00");
        node.put("timeZone", "Asia/Shanghai");
        return node;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    public record CalendarCall(boolean success, String eventId, String message, String response) {
        static CalendarCall ok(String eventId, String response) {
            return new CalendarCall(true, eventId, null, response);
        }

        static CalendarCall fail(String message) {
            return new CalendarCall(false, null, message, null);
        }

        static CalendarCall fail(String message, String response) {
            return new CalendarCall(false, null, message, response);
        }
    }

    public record NoticeCall(boolean success, boolean resumeSent, String message) {
        static NoticeCall ok(boolean resumeSent) {
            return new NoticeCall(true, resumeSent, null);
        }

        static NoticeCall fail(String message) {
            return new NoticeCall(false, false, message);
        }
    }

    /**
     * 已上传到钉盘的简历：优先用 HTTPS 预览链接（PC 可点）；uuid 用于 Storage 授权。
     * {@code appSpace=true} 表示 APP 临时空间（授权最长 1 小时）。
     */
    public record DriveFile(String spaceId, String fileId, String fileName, String openUrl, String uuid,
                            String previewUrl, boolean appSpace) {
        public DriveFile(String spaceId, String fileId, String fileName, String openUrl, String uuid) {
            this(spaceId, fileId, fileName, openUrl, uuid, null, false);
        }

        public DriveFile(String spaceId, String fileId, String fileName, String openUrl, String uuid,
                         String previewUrl) {
            this(spaceId, fileId, fileName, openUrl, uuid, previewUrl, false);
        }

        public DriveFile withAppSpace(boolean app) {
            return new DriveFile(spaceId, fileId, fileName, openUrl, uuid, previewUrl, app);
        }
    }

    public record DingIdentity(String userId, String unionId) {
    }

    public record BusyItem(String status, LocalDateTime start, LocalDateTime end) {
    }

    public record BusySchedule(String unionId, String error, List<BusyItem> items) {
    }
}
