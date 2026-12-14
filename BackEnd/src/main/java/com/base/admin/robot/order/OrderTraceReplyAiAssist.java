package com.base.admin.robot.order;

import com.base.admin.service.AiChatService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Optional;

/**
 * 物流场景话术：先由 AI 判定业务意图，再产出对客回复（禁止关键词规则匹配）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTraceReplyAiAssist {

    public static final String INTENT_UNATTENDED_DROP = "UNATTENDED_DROP";
    public static final String INTENT_PROXY_SIGN = "PROXY_SIGN";
    public static final String INTENT_NEED_ASSIST = "NEED_ASSIST";
    public static final String INTENT_REJECT_UNKNOWN_SENDER = "REJECT_UNKNOWN_SENDER";
    public static final String INTENT_UNKNOWN = "UNKNOWN";

    private static final String SYSTEM = """
            你是生鲜电商客服助理。根据「客服粘贴话术」+「企得宝订单事实」+「物流轨迹」，先判断业务意图，再给出对客标准回复。
            只能从以下 intent 中选一个：
            UNATTENDED_DROP=电话无人接听，包裹放家门口/门卫/驿站
            PROXY_SIGN=家人/公司前台/同事/朋友代签收
            NEED_ASSIST=物流联系不上客户，需购买人协助（请购买人尽快联系取件/冷冻储存等）
            REJECT_UNKNOWN_SENDER=收货人因不清楚发件人而拒收
            UNKNOWN=无法归入以上场景
            禁止用关键词死板匹配；要综合话术与物流描述语义判断。
            只输出一个 JSON 对象，不要 markdown，不要解释：
            {"intent":"...","slots":{"orderNo":"","receiverName":"","mobile":"","shop":"","goods":"","place":"","staff":""},"reply":"..."}
            reply 必须尽量多带回已知订单信息（订单号、门店/渠道、收件人、电话、商品、放置点/门牌、跟单客服、物流状态），用自然中文组织；缺槽位时省略，不要编造。
            """;

    private final AiChatService aiChatService;

    public record Result(String intent, String slotsJson, String reply) {
    }

    public boolean available() {
        try {
            return aiChatService != null && aiChatService.isEnabled();
        } catch (Exception ex) {
            return false;
        }
    }

    public Optional<Result> analyze(String mobile, String orderFacts, String traceFacts) {
        return analyze(mobile, "", orderFacts, traceFacts);
    }

    public Optional<Result> analyze(String mobile, String utteranceFacts, String orderFacts, String traceFacts) {
        if (!available()) {
            return Optional.empty();
        }
        String user = "手机号：" + nullToEmpty(mobile)
                + "\n\n客服粘贴话术解析：\n" + nullToEmpty(utteranceFacts)
                + "\n\n企得宝订单事实：\n" + nullToEmpty(orderFacts)
                + "\n\n物流轨迹：\n" + nullToEmpty(traceFacts);
        try {
            String content = aiChatService.chat(SYSTEM, user, null, 0.1);
            return parse(content);
        } catch (Exception ex) {
            log.warn("trace reply ai failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    static Optional<Result> parse(String content) {
        if (!StringUtils.hasText(content)) {
            return Optional.empty();
        }
        String json = content.trim();
        int start = json.indexOf('{');
        int end = json.lastIndexOf('}');
        if (start >= 0 && end > start) {
            json = json.substring(start, end + 1);
        }
        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(json);
            String intent = root.path("intent").asText("").trim().toUpperCase();
            if (!INTENT_UNATTENDED_DROP.equals(intent)
                    && !INTENT_PROXY_SIGN.equals(intent)
                    && !INTENT_NEED_ASSIST.equals(intent)
                    && !INTENT_REJECT_UNKNOWN_SENDER.equals(intent)
                    && !INTENT_UNKNOWN.equals(intent)) {
                intent = INTENT_UNKNOWN;
            }
            String reply = root.path("reply").asText("").trim();
            String slots = root.path("slots").isMissingNode() ? "{}" : root.path("slots").toString();
            if (!StringUtils.hasText(reply) && INTENT_UNKNOWN.equals(intent)) {
                reply = "已查到物流信息，但暂无法归入标准场景，请人工跟进。";
            }
            if (!StringUtils.hasText(reply)) {
                return Optional.empty();
            }
            return Optional.of(new Result(intent, slots, reply));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
