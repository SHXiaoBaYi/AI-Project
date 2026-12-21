package com.base.admin.robot.order;

import com.base.admin.config.DingTalkProperties;
import com.base.admin.service.DingTalkAppService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/**
 * 用机器人回调里的 downloadCode 下载消息文件。
 * POST /v1.0/robot/messageFiles/download 换临时链接，再取文件字节。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderDingTalkFileClient {

    private static final int MAX_BYTES = 10 * 1024 * 1024;

    private final DingTalkAppService dingTalkAppService;
    private final DingTalkProperties dingTalkProperties;
    private final ObjectMapper objectMapper;
    private final OrderShipRobotService orderShipRobotService;
    private final com.base.admin.service.DingTalkOpenApiGuard openApiGuard;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public record Download(byte[] bytes, String error) {
        public boolean ok() {
            return bytes != null && bytes.length > 0;
        }
    }

    public Download download(String downloadCode, String robotCode) {
        if (!StringUtils.hasText(downloadCode)) {
            return new Download(null, "文件下载码为空");
        }
        DingTalkAppService.Credential cred = credential();
        if (orderShipRobotService.isShipRobot(robotCode)) {
            DingTalkAppService.Credential ship = orderShipRobotService.credential();
            if (ship == null) {
                return new Download(null, "生成发货单机器人未配置密钥，无法下载消息文件");
            }
            cred = ship;
        }
        if (cred == null) {
            return new Download(null, "钉钉应用未配置，无法下载消息文件");
        }
        String code = StringUtils.hasText(robotCode) ? robotCode.trim() : cred.clientId();
        try {
            String token = accessToken(cred);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("downloadCode", downloadCode.trim());
            body.put("robotCode", code);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.dingtalk.com/v1.0/robot/messageFiles/download"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header("x-acs-dingtalk-access-token", token)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = dingSend(request, HttpResponse.BodyHandlers.ofString());
            JsonNode json = objectMapper.readTree(response.body() == null ? "{}" : response.body());
            String url = json.path("downloadUrl").asText("");
            if (!StringUtils.hasText(url)) {
                String msg = json.path("message").asText(json.path("errmsg").asText("未返回下载地址"));
                log.warn("dingtalk file download url failed: {}", msg);
                return new Download(null, "下载消息文件失败：" + msg);
            }
            HttpRequest get = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(40))
                    .GET()
                    .build();
            HttpResponse<byte[]> file = http.send(get, HttpResponse.BodyHandlers.ofByteArray());
            byte[] bytes = file.body();
            if (bytes == null || bytes.length == 0) {
                return new Download(null, "消息文件内容为空");
            }
            if (bytes.length > MAX_BYTES) {
                return new Download(null, "消息文件超过 10MB，无法解析");
            }
            return new Download(bytes, "");
        } catch (Exception ex) {
            log.warn("dingtalk file download failed: {}", ex.getMessage());
            return new Download(null, "下载消息文件异常：" + ex.getMessage());
        }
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
            throw new IllegalStateException("获取钉钉访问凭证失败");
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

    private <T> HttpResponse<T> dingSend(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws java.io.IOException, InterruptedException {
        openApiGuard.beforeCall(request.uri().toString());
        return http.send(request, handler);
    }
}
