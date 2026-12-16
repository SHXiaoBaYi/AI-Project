package com.base.admin.robot.order;

import com.base.admin.service.AiChatService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 用系统已配置的 AI 模型先判断省、地级市、区县，再交给地址引擎补全。
 * 不编造门牌。AI 不可用时由规则兜底，不把失败原因回给业务。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderAddressAiAssist {

    private static final String SYSTEM = """
            你是中国大陆收货地址行政区划助手。先阅读原始地址，判断它属于哪个省、地级市、区或县，再给出补全。
            硬性规则：
            1. 县级市、县不能当成地级市。例如「湖南省邵东市华电新苑」应是省=湖南省，市=邵阳市，区县=邵东市。
            2. 小区、楼盘、新区、商圈能确定区县时必须补上，不要因为原文没写「区」就放弃。例如「襄阳市东津世纪城」区县=东津新区。
            3. 禁止编造、改写门牌号、弄号、楼栋、室号、路名。
            4. 直辖市：province 与 city 都填「上海市」这类全称。
            5. 只有地址里完全没有可判断的地名时才返回 ok=false。能判断就必须 ok=true 并填满省、市、区县。
            6. 只输出一个 JSON 对象，不要 markdown，不要解释。格式：
            {"ok":true,"province":"湖北省","city":"襄阳市","district":"东津新区","reason":"东津世纪城位于东津新区"}
            或 {"ok":false,"reason":"无法判断行政区"}
            """;

    private final AiChatService aiChatService;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, Optional<AdminFill>> cache = new ConcurrentHashMap<>();

    public record AdminFill(String province, String city, String district, String reason) {
    }

    public boolean available() {
        try {
            return aiChatService != null && aiChatService.isEnabled();
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 尝试补全行政区。失败返回 empty（调用方保持 BLOCK）。
     */
    public Optional<AdminFill> completeAdmin(String rawAddress, String province, String city,
                                             String district, String detail) {
        if (!available()) {
            return Optional.empty();
        }
        String key = normalizeKey(rawAddress, province, city, district, detail);
        return cache.computeIfAbsent(key, k -> callModel(rawAddress, province, city, district, detail));
    }

    private Optional<AdminFill> callModel(String raw, String province, String city,
                                          String district, String detail) {
        String user = """
                原始地址：%s
                规则初拆仅供参考，可能把县级市误当成地级市：province=%s；city=%s；district=%s；detail=%s
                请以原始地址为准，先判断正确的省、地级市、区县，再输出 JSON。不要改写道路和门牌。
                """.formatted(
                nullToEmpty(raw),
                nullToEmpty(province),
                nullToEmpty(city),
                nullToEmpty(district),
                nullToEmpty(detail));
        try {
            String content = aiChatService.chat(SYSTEM, user, null, 0.1);
            return parseResponse(content, province, city, district, detail);
        } catch (Exception ex) {
            log.warn("address AI complete failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    /** 供单测：解析模型 JSON，并拒绝改写门牌细节。 */
    static Optional<AdminFill> parseResponse(String content, String province, String city,
                                             String district, String detail) {
        if (!StringUtils.hasText(content)) {
            return Optional.empty();
        }
        String json = extractJson(content);
        try {
            ObjectMapper om = new ObjectMapper();
            JsonNode root = om.readTree(json);
            if (root == null || !root.path("ok").asBoolean(false)) {
                return Optional.empty();
            }
            String p = text(root, "province");
            String c = text(root, "city");
            String d = text(root, "district");
            String reason = text(root, "reason");
            if (!StringUtils.hasText(d)) {
                return Optional.empty();
            }
            // 模型若擅自改写 detail 字段则拒绝（我们根本不采用其 detail）
            if (root.has("detail") && StringUtils.hasText(root.path("detail").asText())
                    && StringUtils.hasText(detail)) {
                String modelDetail = normalizeLoose(root.path("detail").asText());
                String originDetail = normalizeLoose(detail);
                if (!modelDetail.contains(originDetail) && !originDetail.contains(modelDetail)
                        && !digitsOf(modelDetail).equals(digitsOf(originDetail))) {
                    // 数字门牌不一致视为编造
                    if (!digitsOf(originDetail).isEmpty()
                            && !digitsOf(modelDetail).equals(digitsOf(originDetail))) {
                        return Optional.empty();
                    }
                }
            }
            if (!looksAdmin(d)) {
                return Optional.empty();
            }
            String outP = StringUtils.hasText(p) ? p : nullToEmpty(province);
            String outC = StringUtils.hasText(c) ? c : nullToEmpty(city);
            if (!StringUtils.hasText(outP) || !StringUtils.hasText(outC)) {
                return Optional.empty();
            }
            return Optional.of(new AdminFill(outP, outC, d, reason));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private static String extractJson(String content) {
        String s = content.trim();
        if (s.startsWith("```")) {
            int start = s.indexOf('{');
            int end = s.lastIndexOf('}');
            if (start >= 0 && end > start) {
                return s.substring(start, end + 1);
            }
        }
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return s.substring(start, end + 1);
        }
        return s;
    }

    private static boolean looksAdmin(String district) {
        return district.endsWith("区") || district.endsWith("县") || district.endsWith("市")
                || district.endsWith("旗") || district.endsWith("林区") || district.endsWith("新区")
                || district.endsWith("自治县");
    }

    private static String text(JsonNode root, String field) {
        String v = root.path(field).asText("");
        return v == null ? "" : v.trim();
    }

    private static String normalizeLoose(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").replace("-", "");
    }

    private static String digitsOf(String s) {
        if (s == null) {
            return "";
        }
        return s.replaceAll("\\D+", "");
    }

    private static String normalizeKey(String raw, String province, String city, String district, String detail) {
        return normalizeLoose(raw) + "|" + normalizeLoose(province) + "|" + normalizeLoose(city)
                + "|" + normalizeLoose(district) + "|" + normalizeLoose(detail);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
