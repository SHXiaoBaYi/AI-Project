package com.base.admin.robot.order;

import com.base.admin.service.AiChatService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    private static final String BATCH_SYSTEM = """
            你是中国大陆收货地址行政区划助手。下面有多条原始收货地址，请逐条判断省、地级市、区或县。
            硬性规则：
            1. 以每条「原始地址」为准。县级市、县不能当成地级市。例如「湖南省邵东市华电新苑」省=湖南省，市=邵阳市，区县=邵东市。
            2. 县级市要补出所属地级市。区县简称（例如「沙区」）要补成正式区县名。路名、街道、小区、楼盘、校区能确定区县时必须补上。区县必须带区、县、市或旗后缀。
            3. 禁止编造、改写门牌号、弄号、楼栋、室号、路名。不要输出 detail。
            4. 直辖市：province 与 city 都填「上海市」这类全称。
            5. 「中国」开头忽略。「某某市区」后面如果直接是路、街、弄、号院，那个「区」不是区县名。「经区」这类一两个字的简称，要还原成该市正式区县名。
            6. 原文已经有路、街、巷、弄、大道、号院或小区时，必须选出区县，禁止 ok=false。只有完全没有地名时才 ok=false。
            7. 只输出一个 JSON 对象，不要 markdown。items 与输入的 i 一一对应，每条都要返回：
            {"items":[{"i":0,"ok":true,"province":"辽宁省","city":"鞍山市","district":"铁东区","reason":"湖南街道位于铁东区"}]}
            """;

    private static final int BATCH_SIZE = 30;

    private final AiChatService aiChatService;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, Optional<AdminFill>> cache = new ConcurrentHashMap<>();

    public record AdminFill(String province, String city, String district, String reason) {
    }

    /** 一批地址里的一条。字段与单条补全时的规则初拆一致，用于缓存键。 */
    public record AdminRequest(String raw, String province, String city, String district, String detail) {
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
        Optional<AdminFill> first = cache.computeIfAbsent(key, k -> callModel(rawAddress, province, city, district, detail));
        if (first.isPresent() || !placeLike(detail)) {
            return first;
        }
        String retryKey = key + "|place";
        if (cache.containsKey(retryKey)) {
            return cache.get(retryKey);
        }
        Optional<AdminFill> second = callModelPlace(rawAddress, province, city, district, detail);
        cache.put(retryKey, second);
        return second;
    }

    /**
     * 同一批发货单里缺省市区的地址一次问完，结果写入缓存。之后单条补全直接命中缓存。
     */
    public void completeBatch(List<AdminRequest> requests) {
        if (!available() || requests == null || requests.isEmpty()) {
            return;
        }
        List<AdminRequest> pending = new ArrayList<>();
        for (AdminRequest req : requests) {
            if (req == null || !StringUtils.hasText(req.raw())) {
                continue;
            }
            String key = keyOf(req);
            if (cache.containsKey(key)) {
                continue;
            }
            boolean duplicated = false;
            for (AdminRequest exist : pending) {
                if (key.equals(keyOf(exist))) {
                    duplicated = true;
                    break;
                }
            }
            if (!duplicated) {
                pending.add(req);
            }
        }
        for (int from = 0; from < pending.size(); from += BATCH_SIZE) {
            List<AdminRequest> chunk = pending.subList(from, Math.min(pending.size(), from + BATCH_SIZE));
            try {
                String content = aiChatService.chat(BATCH_SYSTEM, batchUser(chunk), null, 0.1);
                Map<Integer, Optional<AdminFill>> parsed = parseBatchResponse(content, chunk);
                List<AdminRequest> again = new ArrayList<>();
                for (int i = 0; i < chunk.size(); i++) {
                    Optional<AdminFill> fill = parsed.getOrDefault(i, Optional.empty());
                    remember(chunk.get(i), fill);
                    if (fill.isEmpty() && placeLike(chunk.get(i).detail())) {
                        again.add(chunk.get(i));
                    }
                }
                if (!again.isEmpty()) {
                    String second = aiChatService.chat(BATCH_SYSTEM, batchPlaceUser(again), null, 0.1);
                    Map<Integer, Optional<AdminFill>> retried = parseBatchResponse(second, again);
                    for (int i = 0; i < again.size(); i++) {
                        cache.put(keyOf(again.get(i)) + "|place", retried.getOrDefault(i, Optional.empty()));
                    }
                }
                log.info("address AI batch done, size={}", chunk.size());
            } catch (Exception ex) {
                log.warn("address AI batch failed: {}", ex.getMessage());
            }
        }
    }

    void remember(AdminRequest req, Optional<AdminFill> fill) {
        cache.put(keyOf(req), fill == null ? Optional.empty() : fill);
    }

    private static String keyOf(AdminRequest req) {
        return normalizeKey(req.raw(), req.province(), req.city(), req.district(), req.detail());
    }

    private static String batchUser(List<AdminRequest> chunk) {
        StringBuilder sb = new StringBuilder();
        sb.append("请逐条判断省、地级市、区县。不要改写道路和门牌。\n");
        for (int i = 0; i < chunk.size(); i++) {
            AdminRequest req = chunk.get(i);
            sb.append(i).append(". 原始地址：").append(nullToEmpty(req.raw()))
                    .append("\n   规则初拆仅供参考：province=").append(nullToEmpty(req.province()))
                    .append("；city=").append(nullToEmpty(req.city()))
                    .append("；district=").append(nullToEmpty(req.district()))
                    .append("；detail=").append(nullToEmpty(req.detail()))
                    .append('\n');
        }
        return sb.toString();
    }

    private static String batchPlaceUser(List<AdminRequest> chunk) {
        StringBuilder sb = new StringBuilder();
        sb.append("这些地址已经有路、街、弄、号院或小区，上一次没有给出区县。必须逐条选出正式区县，禁止 ok=false。\n");
        for (int i = 0; i < chunk.size(); i++) {
            AdminRequest req = chunk.get(i);
            String candidates = String.join("、", OrderCountyCities.districtsOf(req.province(), req.city()));
            sb.append(i).append(". 原始地址：").append(nullToEmpty(req.raw()))
                    .append("\n   规则初拆：province=").append(nullToEmpty(req.province()))
                    .append("；city=").append(nullToEmpty(req.city()))
                    .append("；detail=").append(nullToEmpty(req.detail()))
                    .append("\n   该市正式区县：").append(candidates.isEmpty() ? "未列出，仍要填写" : candidates)
                    .append('\n');
        }
        return sb.toString();
    }

    /** 供单测：解析批量 JSON。键是输入序号 i。 */
    static Map<Integer, Optional<AdminFill>> parseBatchResponse(String content, List<AdminRequest> chunk) {
        Map<Integer, Optional<AdminFill>> out = new LinkedHashMap<>();
        if (!StringUtils.hasText(content) || chunk == null || chunk.isEmpty()) {
            return out;
        }
        try {
            JsonNode root = new ObjectMapper().readTree(extractJson(content));
            JsonNode items = root.isArray() ? root : root.path("items");
            if (!items.isArray()) {
                return out;
            }
            int fallback = 0;
            for (JsonNode item : items) {
                int i = item.path("i").asInt(item.path("id").asInt(-1));
                if (i < 0) {
                    i = fallback;
                }
                fallback++;
                if (i < 0 || i >= chunk.size() || out.containsKey(i)) {
                    continue;
                }
                AdminRequest req = chunk.get(i);
                out.put(i, parseResponse(item.toString(), req.province(), req.city(), req.district(), req.detail()));
            }
        } catch (Exception ex) {
            return out;
        }
        return out;
    }

    /** 路、街、弄、号院、小区能确定区县，第一次没给出时再问一次，并带上该市正式区县。 */
    private Optional<AdminFill> callModelPlace(String raw, String province, String city,
                                               String district, String detail) {
        String candidates = String.join("、", OrderCountyCities.districtsOf(province, city));
        String user = """
                原始地址：%s
                规则初拆：province=%s；city=%s；district=%s；detail=%s
                该市正式区县：%s
                这条地址里已经有路名、街道、弄堂、号院或小区。「市区」里单独的区、以及「经区」这类简称，都不是放弃的理由。
                必须从正式区县里选出一个，ok=true。不要编造门牌。只输出 JSON。
                """.formatted(
                nullToEmpty(raw),
                nullToEmpty(province),
                nullToEmpty(city),
                nullToEmpty(district),
                candidates.isEmpty() ? "（未列出，仍要按行政区划填写）" : candidates);
        try {
            String content = aiChatService.chat(SYSTEM, user, null, 0.1);
            return parseResponse(content, province, city, district, detail);
        } catch (Exception ex) {
            log.warn("address AI place retry failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    static boolean placeLike(String detail) {
        if (!StringUtils.hasText(detail)) {
            return false;
        }
        return detail.contains("路") || detail.contains("街") || detail.contains("巷")
                || detail.contains("弄") || detail.contains("大道") || detail.contains("号院")
                || detail.contains("小区") || detail.contains("苑") || detail.contains("园")
                || detail.contains("校区") || detail.contains("山庄") || detail.contains("大厦")
                || detail.contains("广场") || detail.contains("社区");
    }

    Optional<AdminFill> callModel(String raw, String province, String city,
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
