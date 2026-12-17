package com.base.admin.robot.order;

import com.base.admin.config.AiProperties;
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
 * 把完整收货地址交给系统已配置的 DeepSeek，判断省、地级市、区县。
 * 不先做规则拆分，不编造门牌。模型不可用或判断不了时返回空，由地址引擎记为未补全。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderAddressAiAssist {

    private static final String SYSTEM = """
            你是中国大陆收货地址行政区划助手。输入是一条完整收货地址，请直接判断它的省、地级市、区或县。
            硬性规则：
            1. 只根据这条完整地址判断，不要等待别的拆分结果。县级市、县不能当成地级市。例如「湖南省邵东市华电新苑」省=湖南省，市=邵阳市，区县=邵东市。
            2. 小区、楼盘、路名、街道、校区能确定区县时必须补上。区县必须带区、县、市或旗后缀。例如「襄阳市东津世纪城」区县=东津新区。
            3. 禁止编造、改写门牌号、弄号、楼栋、室号、路名。不要输出 detail。
            4. 直辖市：province 与 city 都填「上海市」这类全称。
            5. 「经区」要还原成该市的经济技术开发区。「某某市区」后面如果直接是路、街、弄、号院，那个「区」不是区县名，仍要选出正式区县。
            6. 只有地址里完全没有可判断的地名时才返回 ok=false。能判断就必须 ok=true，province、city、district 都不能是空字符串。
            7. 只输出一个 JSON 对象，不要 markdown，不要解释。格式：
            {"ok":true,"province":"湖北省","city":"襄阳市","district":"东津新区","reason":"东津世纪城位于东津新区"}
            或 {"ok":false,"reason":"无法判断行政区"}
            """;

    private static final String BATCH_SYSTEM = """
            你是中国大陆收货地址行政区划助手。下面每条都是完整收货地址，请逐条判断省、地级市、区或县。
            硬性规则：
            1. 只看每条完整地址，不要依赖别的拆分。县级市、县不能当成地级市。例如「湖南省邵东市华电新苑」省=湖南省，市=邵阳市，区县=邵东市。
            2. 县级市要补出所属地级市。区县简称（例如「沙区」）要补成正式区县名。路名、街道、小区、楼盘、校区能确定区县时必须补上。区县必须带区、县、市或旗后缀。
            3. 禁止编造、改写门牌号、弄号、楼栋、室号、路名。不要输出 detail。
            4. 直辖市：province 与 city 都填「上海市」这类全称。
            5. 「经区」要还原成该市的经济技术开发区。「某某市区」后面如果直接是路、街、弄、号院，那个「区」不是区县名，仍要选出正式区县。
            6. 原文能看出路、街、小区或县市时，必须选出区县，禁止 ok=false，district 不能是空字符串。只有完全没有地名时才 ok=false。
            7. 只输出一个 JSON 对象，不要 markdown。items 与输入的 i 一一对应，每条都要返回：
            {"items":[{"i":0,"ok":true,"province":"辽宁省","city":"鞍山市","district":"铁东区","reason":"湖南街道位于铁东区"}]}
            """;

    private static final int BATCH_SIZE = 30;
    /** 地址补全只用系统里配置的 DeepSeek，不走其它厂商。 */
    private static final String ADDRESS_PROVIDER = AiProperties.PROVIDER_DEEPSEEK;

    private final AiChatService aiChatService;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, Optional<AdminFill>> cache = new ConcurrentHashMap<>();

    public record AdminFill(String province, String city, String district, String reason) {
    }

    /** 订单模型没给出地址时，补地址模型返回的一条收货地址。字段全部来自模型。 */
    public record DroppedFill(String receiverMobile, String province, String city, String district, String detail) {
    }

    private static final String DROPPED_SYSTEM = """
            订单解析没有给出收货地址。请阅读整段订单文字，为每个收件人补全省、地级市、区县和详细地址。
            硬性规则：
            1. 只输出一个 JSON 对象，不要 markdown，不要解释。
            2. 路名、小区、街道能确定区县时必须补上。district 必须带区、县、市或旗，不能是空字符串。
            3. detail 只写街道、门牌、楼栋、室号。不要把省、市、区县再写进 detail。
            4. 不要把订单原文整段原样放进 province、city、district 或 detail。
            5. receiverMobile 用订单里该收件人的手机号，没有就空字符串。
            {"items":[{"receiverMobile":"13800138000","province":"浙江省","city":"杭州市","district":"西湖区","detail":"文三路1号星洲花园1幢101室"}]}
            """;

    /** 一批地址里的一条。字段与单条补全时的规则初拆一致，用于缓存键。 */
    public record AdminRequest(String raw, String province, String city, String district, String detail) {
    }

    public boolean available() {
        try {
            return aiChatService != null && aiChatService.isProviderConfigured(ADDRESS_PROVIDER);
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 用完整地址判断省市区。失败返回 empty（调用方记为未补全）。
     * province/city/district/detail 参数保留给旧调用，不参与判断。
     */
    public Optional<AdminFill> completeAdmin(String rawAddress, String province, String city,
                                             String district, String detail) {
        if (!StringUtils.hasText(rawAddress) || (aiChatService == null && !available())) {
            return Optional.empty();
        }
        String key = keyOfRaw(rawAddress);
        Optional<AdminFill> cached = cache.get(key);
        if (cached != null && cached.isPresent()) {
            return cached;
        }
        Optional<AdminFill> fill = callModel(rawAddress, province, city, district, detail);
        if (fill.isPresent()) {
            cache.put(key, fill);
        }
        return fill;
    }

    /**
     * 订单模型漏了地址时调用。只返回模型判断出的省市区和详细地址。
     */
    public List<DroppedFill> completeDropped(String orderText) {
        if (!StringUtils.hasText(orderText) || !available() || aiChatService == null) {
            return List.of();
        }
        try {
            String content = aiChatService.chat(DROPPED_SYSTEM, "订单文字：\n" + orderText.trim(), ADDRESS_PROVIDER, 0.1);
            List<DroppedFill> fills = parseDropped(content);
            log.info("address model completed dropped address, size={}", fills.size());
            return fills;
        } catch (Exception ex) {
            log.warn("address model dropped-address failed: {}", ex.getMessage());
            return List.of();
        }
    }

    static List<DroppedFill> parseDropped(String content) {
        List<DroppedFill> out = new ArrayList<>();
        if (!StringUtils.hasText(content)) {
            return out;
        }
        try {
            JsonNode root = new ObjectMapper().readTree(extractJson(content));
            JsonNode items = root.isArray() ? root : root.path("items");
            if (!items.isArray()) {
                DroppedFill one = droppedOf(root);
                if (one != null) {
                    out.add(one);
                }
                return out;
            }
            for (JsonNode item : items) {
                DroppedFill fill = droppedOf(item);
                if (fill != null) {
                    out.add(fill);
                }
            }
        } catch (Exception ex) {
            return out;
        }
        return out;
    }

    private static DroppedFill droppedOf(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String district = text(node, "district");
        String province = text(node, "province");
        String city = text(node, "city");
        if (!StringUtils.hasText(district) || !looksAdmin(district)
                || !StringUtils.hasText(province) || !StringUtils.hasText(city)) {
            return null;
        }
        return new DroppedFill(text(node, "receiverMobile"), province, city, district, text(node, "detail"));
    }

    /**
     * 同一批发货单里缺省市区的地址一次问完，结果写入缓存。之后单条补全直接命中缓存。
     */
    public void completeBatch(List<AdminRequest> requests) {
        if (aiChatService == null || requests == null || requests.isEmpty()) {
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
                String content = aiChatService.chat(BATCH_SYSTEM, batchUser(chunk), ADDRESS_PROVIDER, 0.1);
                Map<Integer, Optional<AdminFill>> parsed = parseBatchResponse(content, chunk);
                for (int i = 0; i < chunk.size(); i++) {
                    Optional<AdminFill> fill = parsed.getOrDefault(i, Optional.empty());
                    if (fill.isPresent()) {
                        remember(chunk.get(i), fill);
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
        return keyOfRaw(req.raw());
    }

    private static String keyOfRaw(String raw) {
        return normalizeLoose(raw);
    }

    private static String batchUser(List<AdminRequest> chunk) {
        StringBuilder sb = new StringBuilder();
        sb.append("请逐条根据完整地址判断省、地级市、区县。不要改写道路和门牌。\n");
        for (int i = 0; i < chunk.size(); i++) {
            AdminRequest req = chunk.get(i);
            sb.append(i).append(". 完整地址：").append(nullToEmpty(req.raw())).append('\n');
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

    Optional<AdminFill> callModel(String raw, String province, String city,
                                          String district, String detail) {
        String user = """
                完整地址：%s
                请直接判断这条地址的省、地级市、区县，再输出 JSON。不要改写道路和门牌。
                """.formatted(nullToEmpty(raw));
        try {
            String content = aiChatService.chat(SYSTEM, user, ADDRESS_PROVIDER, 0.1);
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
            if (root == null || root.isNull()) {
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

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
