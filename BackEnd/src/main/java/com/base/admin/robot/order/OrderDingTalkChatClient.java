package com.base.admin.robot.order;

import com.base.admin.config.DingTalkProperties;
import com.base.admin.service.DingTalkAppService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 用企业内部应用凭证调用钉钉接口，按群 openConversationId 拉取时间窗内的群消息。
 * 机器人已在群内，使用应用 accessToken，不依赖本机 dws。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderDingTalkChatClient {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final DingTalkAppService dingTalkAppService;
    private final DingTalkProperties dingTalkProperties;
    private final ObjectMapper objectMapper;
    private final OrderImportProperties properties;
    private final com.base.admin.service.DingTalkOpenApiGuard openApiGuard;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public record ListResult(String json, boolean ok, String error) {
    }

    public ListResult listGroupMessages(String openConversationId, LocalDateTime windowStart) {
        // 钉钉没有按群拉取历史消息的开放接口。群消息来自机器人回调落库，文件来自群文件空间。
        return new ListResult("{\"messages\":[]}", true, "");
    }

    ListResult listGroupMessagesUnused(String openConversationId, LocalDateTime windowStart) {
        DingTalkAppService.Credential cred = credential();
        if (cred == null) {
            return new ListResult("", false, "钉钉应用未配置，无法用机器人凭证拉取群消息");
        }
        try {
            String token = accessToken(cred);
            long startMs = windowStart.atZone(SHANGHAI).toInstant().toEpochMilli();
            long endMs = System.currentTimeMillis();
            ArrayNode all = objectMapper.createArrayNode();
            String nextToken = "";
            int pages = Math.max(1, properties.getChatPullPageLimit());
            String lastError = "";
            boolean anyOk = false;
            for (int page = 0; page < pages; page++) {
                JsonNode resp = queryPage(token, cred.clientId(), openConversationId, startMs, endMs, nextToken);
                if (resp == null) {
                    lastError = "钉钉群消息接口无响应";
                    break;
                }
                if (isMissingApi(resp)) {
                    lastError = brief(resp);
                    break;
                }
                if (resp.has("code") && StringUtils.hasText(resp.path("code").asText())
                        && !"0".equals(resp.path("code").asText())
                        && !resp.path("success").asBoolean(true)) {
                    return new ListResult("", false, "钉钉拉取群消息失败：" + brief(resp));
                }
                if (resp.has("errcode") && resp.path("errcode").asInt(0) != 0) {
                    return new ListResult("", false, "钉钉拉取群消息失败：" + brief(resp));
                }
                anyOk = true;
                collectMessages(resp, all);
                boolean hasMore = resp.path("hasMore").asBoolean(false)
                        || resp.path("result").path("hasMore").asBoolean(false);
                String next = firstText(resp, "nextToken", "nextCursor");
                if (!StringUtils.hasText(next)) {
                    next = firstText(resp.path("result"), "nextToken", "nextCursor");
                }
                if (!hasMore || !StringUtils.hasText(next) || next.equals(nextToken)) {
                    break;
                }
                nextToken = next;
            }
            if (!anyOk) {
                return new ListResult("", false, "钉钉拉取群消息失败：" + lastError);
            }
            ObjectNode root = objectMapper.createObjectNode();
            root.set("messages", all);
            return new ListResult(root.toString(), true, "");
        } catch (Exception ex) {
            log.warn("dingtalk list group messages failed cid={}: {}", openConversationId, ex.getMessage());
            return new ListResult("", false, "钉钉拉取群消息异常：" + ex.getMessage());
        }
    }

    private JsonNode queryPage(String token, String robotCode, String cid, long startMs, long endMs, String nextToken)
            throws Exception {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("openConversationId", cid);
        body.put("robotCode", robotCode);
        body.put("startTime", startMs);
        body.put("endTime", endMs);
        body.put("maxResults", 50);
        body.put("nextToken", nextToken == null ? "" : nextToken);

        String[] paths = {
                "https://api.dingtalk.com/v1.0/im/conversations/messages/query",
                "https://api.dingtalk.com/v1.0/robot/groupMessages/list",
                "https://api.dingtalk.com/v1.0/im/robots/groupMessages/query"
        };
        JsonNode last = null;
        for (String url : paths) {
            JsonNode resp = post(url, token, body);
            last = resp;
            if (resp != null && !isMissingApi(resp)) {
                return resp;
            }
        }
        return last;
    }

    private JsonNode post(String url, String token, ObjectNode body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(Math.max(15, properties.getChatPullTimeoutSeconds())))
                .header("Content-Type", "application/json")
                .header("x-acs-dingtalk-access-token", token)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
        String raw = response.body() == null ? "" : response.body();
        if (!StringUtils.hasText(raw)) {
            ObjectNode empty = objectMapper.createObjectNode();
            empty.put("code", "http." + response.statusCode());
            empty.put("message", "空响应 HTTP " + response.statusCode());
            return empty;
        }
        try {
            JsonNode node = objectMapper.readTree(raw);
            if (node instanceof ObjectNode obj && response.statusCode() >= 400 && !obj.has("httpStatus")) {
                obj.put("httpStatus", response.statusCode());
            }
            return node;
        } catch (Exception ex) {
            ObjectNode err = objectMapper.createObjectNode();
            err.put("code", "http." + response.statusCode());
            err.put("message", raw.length() > 300 ? raw.substring(0, 300) : raw);
            return err;
        }
    }

    private static boolean isMissingApi(JsonNode resp) {
        if (resp == null) {
            return true;
        }
        int status = resp.path("httpStatus").asInt(0);
        String code = resp.path("code").asText("");
        String msg = (resp.path("message").asText("") + " " + resp.path("errmsg").asText("")).toLowerCase();
        return status == 404
                || code.contains("InvalidAction.NotFound")
                || code.contains("notFound")
                || msg.contains("not found")
                || msg.contains("不存在的接口")
                || msg.contains("invalidaction");
    }

    private void collectMessages(JsonNode resp, ArrayNode out) {
        List<JsonNode> found = new ArrayList<>();
        findMessageArrays(resp, found);
        for (JsonNode msg : found) {
            out.add(msg);
        }
    }

    private void findMessageArrays(JsonNode node, List<JsonNode> out) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                if (child != null && child.isObject() && looksLikeMessage(child)) {
                    out.add(child);
                } else {
                    findMessageArrays(child, out);
                }
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        String[] names = {"messages", "messageList", "items", "list", "records"};
        for (String name : names) {
            JsonNode arr = node.get(name);
            if (arr != null && arr.isArray()) {
                for (JsonNode child : arr) {
                    if (child != null && child.isObject()) {
                        out.add(child);
                    }
                }
                return;
            }
        }
        if (node.has("result")) {
            findMessageArrays(node.get("result"), out);
        }
        if (node.has("data")) {
            findMessageArrays(node.get("data"), out);
        }
    }

    private static boolean looksLikeMessage(JsonNode node) {
        return node.has("text") || node.has("content") || node.has("msgContent")
                || node.has("messageContent") || node.has("msgtype") || node.has("msgType");
    }

    private String accessToken(DingTalkAppService.Credential credential) throws Exception {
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
        JsonNode json = objectMapper.readTree(response.body() == null ? "{}" : response.body());
        String token = json.path("accessToken").asText("");
        if (!StringUtils.hasText(token)) {
            throw new IllegalStateException("获取钉钉访问凭证失败：" + brief(json));
        }
        return token;
    }

    private DingTalkAppService.Credential credential() {
        DingTalkAppService.Credential stored = dingTalkAppService.credential();
        if (stored != null) {
            return stored;
        }
        if (dingTalkProperties.isEnabled()
                && StringUtils.hasText(dingTalkProperties.getClientId())
                && StringUtils.hasText(dingTalkProperties.getClientSecret())) {
            return new DingTalkAppService.Credential(
                    dingTalkProperties.getClientId().trim(), dingTalkProperties.getClientSecret().trim());
        }
        return null;
    }

    private static String firstText(JsonNode node, String... keys) {
        if (node == null || node.isMissingNode()) {
            return "";
        }
        for (String key : keys) {
            String v = node.path(key).asText("");
            if (StringUtils.hasText(v)) {
                return v;
            }
        }
        return "";
    }

    private static String brief(JsonNode json) {
        if (json == null) {
            return "";
        }
        String msg = json.path("message").asText(json.path("errmsg").asText(json.path("code").asText("")));
        return msg == null ? "" : msg;
    }

    private <T> HttpResponse<T> dingSend(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws java.io.IOException, InterruptedException {
        openApiGuard.beforeCall(request.uri().toString());
        return http.send(request, handler);
    }
}
