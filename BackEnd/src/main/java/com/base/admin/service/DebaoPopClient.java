package com.base.admin.service;

import com.base.admin.domain.dto.OnlineKfDebaoTestDTO;
import com.base.admin.domain.vo.OnlineKfDebaoTestVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 企业得宝(7debao) POP 网关连接测试客户端。
 *
 * <p>按开放平台「公共参数」说明实现：
 * <ul>
 *   <li>网关：正式 {@code https://api.7debao.com/router/api}，测试 {@code https://apitest.7debao.com/router/api}</li>
 *   <li>公共参数：client_id / method / partner_id / timestamp / v / format，全部按字母序排列</li>
 *   <li>签名：secret + 按序拼接(参数名+参数值) + secret，MD5 小写 32 位（secret 首尾各拼一次）</li>
 *   <li>请求：公共参数拼在 URL 上，业务参数放 body，POST，Content-Type=application/json</li>
 * </ul>
 * 只做连通性测试，凭证仅在本方法内使用，不落库、不打日志。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DebaoPopClient {

    public static final String GATEWAY_PROD = "https://api.7debao.com/router/api";
    public static final String GATEWAY_TEST = "https://apitest.7debao.com/router/api";
    public static final String DEFAULT_PARTNER_ID = "foonsu-sdk-java-httpdns-20191113";
    public static final String DEFAULT_METHOD = "foonsu.erp.warehouse.list";

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    public OnlineKfDebaoTestVO testConnection(OnlineKfDebaoTestDTO dto) {
        boolean prod = "prod".equalsIgnoreCase(StringUtils.hasText(dto.getEnv()) ? dto.getEnv() : "test");
        String gateway = prod ? GATEWAY_PROD : GATEWAY_TEST;
        String clientId = StringUtils.hasText(dto.getClientId()) ? dto.getClientId().trim() : "";
        String secret = StringUtils.hasText(dto.getClientSecret()) ? dto.getClientSecret().trim() : "";
        if (clientId.isEmpty() || secret.isEmpty()) {
            throw new IllegalArgumentException("缺少 client_id 或 client_secret，且没有已保存的企得宝配置");
        }
        String partnerId = StringUtils.hasText(dto.getPartnerId()) ? dto.getPartnerId().trim() : DEFAULT_PARTNER_ID;
        String method = StringUtils.hasText(dto.getMethod()) ? dto.getMethod().trim() : DEFAULT_METHOD;

        OnlineKfDebaoTestVO vo = new OnlineKfDebaoTestVO();
        vo.setGateway(gateway);
        vo.setMethod(method);

        // 公共参数按字母序排列（TreeMap 天然有序），与签名用的顺序保持一致
        Map<String, String> common = new TreeMap<>();
        common.put("client_id", clientId);
        common.put("format", "json");
        common.put("method", method);
        common.put("partner_id", partnerId);
        common.put("timestamp", String.valueOf(Instant.now().getEpochSecond()));
        common.put("v", "1.0");

        String sign = sign(common, secret);
        vo.setSign(sign);
        vo.getCommonParams().putAll(common);

        StringBuilder url = new StringBuilder(gateway).append('?');
        for (Map.Entry<String, String> entry : common.entrySet()) {
            url.append(entry.getKey()).append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
                    .append('&');
        }
        url.append("sign=").append(sign);
        vo.setRequestUrl(url.toString());

        String body = "{}";
        try {
            if (dto.getBizParams() != null && !dto.getBizParams().isEmpty()) {
                body = objectMapper.writeValueAsString(dto.getBizParams());
            }
        } catch (Exception e) {
            vo.setSuccess(false);
            vo.setError("业务参数不是合法的 JSON 对象：" + e.getMessage());
            return vo;
        }
        vo.setRequestBody(body);

        long start = System.currentTimeMillis();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url.toString()))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            long elapsed = System.currentTimeMillis() - start;
            vo.setElapsedMs(elapsed);
            vo.setHttpStatus(response.statusCode());
            vo.setResponseBody(response.body());
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            vo.setSuccess(ok);
            if (!ok) {
                vo.setError("网关返回 HTTP " + response.statusCode() + "，请检查凭证与签名参数");
            }
            return vo;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            vo.setSuccess(false);
            vo.setError("请求被中断");
            return vo;
        } catch (Exception e) {
            vo.setElapsedMs(System.currentTimeMillis() - start);
            vo.setSuccess(false);
            vo.setError("无法连接网关：" + e.getMessage());
            return vo;
        }
    }

    /**
     * POP MD5 签名：secret + 按字母序拼接的(参数名+参数值) + secret，MD5 小写 32 位。
     */
    public static String sign(Map<String, String> sortedCommonParams, String clientSecret) {
        StringBuilder plain = new StringBuilder(clientSecret);
        for (Map.Entry<String, String> entry : sortedCommonParams.entrySet()) {
            plain.append(entry.getKey()).append(entry.getValue());
        }
        plain.append(clientSecret);
        return md5Hex(plain.toString());
    }

    private static String md5Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("MD5 摘要不可用", e);
        }
    }
}
