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
            你是生鲜电商客服助理。只根据客服粘贴的第一段跟单话术判断场景，不要编造话术里没有的放置点或代签人。
            只能从以下 intent 中选一个：
            UNATTENDED_DROP=电话无人接听，包裹已经放到家门口/门卫/驿站等指定位置
            PROXY_SIGN=家人、公司前台、同事或朋友已经代签收
            NEED_ASSIST=物流联系不上收货人，需要购买人协助确认派送时间或转告
            REJECT_UNKNOWN_SENDER=收货人因为不清楚寄件人是谁而拒收或暂不签收
            UNKNOWN=无法归入以上四个场景
            综合整段话的意思判断，不要只抓单个词。
            只输出一个 JSON 对象，不要 markdown，不要解释，不要写给客户的长回复：
            {"intent":"...","place":"","proxyWho":"","buyerName":""}
            place 只填话术里的放置位置（如家门口、门卫、驿站、门牌），没有就空字符串。
            proxyWho 只填代签的人或代收点，没有就空字符串。
            buyerName 只填话术里点名的购买人/发货人，没有就空字符串。
            """;

    private final AiChatService aiChatService;

    public record Result(String intent, String slotsJson, String reply) {
    }

    /** AI 从第一段话术里抽出的场景。reply 由模板生成，不采用模型自由发挥的长文。 */
    public record Scene(String intent, String place, String proxyWho, String buyerName) {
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
        Optional<Scene> scene = classify(utteranceFacts);
        if (scene.isEmpty()) {
            return Optional.empty();
        }
        Scene s = scene.get();
        return Optional.of(new Result(s.intent(), sceneJson(s), ""));
    }

    /** 先分析客服粘贴的第一段话，判断四个标准场景中的哪一个。 */
    public Optional<Scene> classify(String utterance) {
        if (!available() || !StringUtils.hasText(utterance)) {
            return Optional.empty();
        }
        try {
            String content = aiChatService.chat(SYSTEM, "客服粘贴的第一段话：\n" + utterance.trim(), null, 0.1);
            return parseScene(content);
        } catch (Exception ex) {
            log.warn("trace scene ai failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 按四个标准场景填槽，生成给客户的回复。缺的人名、商品、位置用已有事实补上，不改模板句子。
     */
    public static String renderReply(String intent, String receiverName, String goodsName,
                                     String place, String proxyWho, String buyerName) {
        String receiver = blank(receiverName, "收件人");
        String goods = blank(goodsName, "商品");
        String dropPlace = blank(place, "指定位置");
        String signer = blank(proxyWho, "代收人");
        String code = intent == null ? "" : intent.trim().toUpperCase();
        String assistHead = StringUtils.hasText(buyerName) ? buyerName.trim() + "，您好！" : "您好！";
        return switch (code) {
            case INTENT_UNATTENDED_DROP -> "您好，您为【" + receiver + "】购买的【" + goods
                    + "】目前物流反馈电话暂时无法接通，包裹已放置在【" + dropPlace
                    + "】。为避免生鲜商品解冻影响品质，麻烦您提醒收件人尽快取件，并放入冰箱冷冻保存。感谢您的理解与配合，如有需要协助的地方，随时联系我们。";
            case INTENT_PROXY_SIGN -> "您好，您购买的给【" + receiver + "】的货品【" + goods
                    + "】物流今日反馈已由【" + signer
                    + "】签收。麻烦您帮忙转告收件人尽快取件，并放入冰箱冷冻保存，以免影响商品品质。感谢您的耐心与配合。";
            case INTENT_NEED_ASSIST -> assistHead + "您购买的【" + goods
                    + "】目前物流反馈暂时无法联系上收货人【" + receiver
                    + "】，配送暂时未能完成。想麻烦您协助确认一下：收货人什么时间方便接收？是否还有其他可以联系到对方的号码？或者麻烦您帮忙转告对方，方便时回复我们一个合适的派送时间，我们再通知物流安排配送。商品需要冷冻保存，为了尽快送达，辛苦您协助跟进，感谢理解！";
            case INTENT_REJECT_UNKNOWN_SENDER -> "您好，您寄给【" + receiver + "】的【" + goods
                    + "】目前物流反馈：收货人因暂时不清楚寄件人信息，暂未签收。为不影响商品品质和后续配送，麻烦您这边主动联系收件人说明一下，或回复我们是否需要协助转告。待确认后，我们可以根据双方方便的时间安排重新派送。给您添麻烦了，感谢理解与配合。";
            default -> "";
        };
    }

    static Optional<Scene> parseScene(String content) {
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
            JsonNode root = new ObjectMapper().readTree(json);
            String intent = normalizeIntent(root.path("intent").asText(""));
            String place = firstText(root, "place", "dropPlace");
            String proxyWho = firstText(root, "proxyWho", "signer");
            String buyerName = firstText(root, "buyerName", "senderName");
            JsonNode slots = root.path("slots");
            if (slots.isObject()) {
                if (!StringUtils.hasText(place)) {
                    place = firstText(slots, "place");
                }
                if (!StringUtils.hasText(proxyWho)) {
                    proxyWho = firstText(slots, "proxyWho");
                }
                if (!StringUtils.hasText(buyerName)) {
                    buyerName = firstText(slots, "buyerName");
                }
            }
            return Optional.of(new Scene(intent, place, proxyWho, buyerName));
        } catch (Exception ex) {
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
            String intent = normalizeIntent(root.path("intent").asText(""));
            String reply = root.path("reply").asText("").trim();
            String slots = root.path("slots").isMissingNode() ? sceneJson(new Scene(intent,
                    firstText(root, "place"), firstText(root, "proxyWho"), firstText(root, "buyerName")))
                    : root.path("slots").toString();
            return Optional.of(new Result(intent, slots, reply));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private static String normalizeIntent(String raw) {
        String intent = raw == null ? "" : raw.trim().toUpperCase();
        if (!INTENT_UNATTENDED_DROP.equals(intent)
                && !INTENT_PROXY_SIGN.equals(intent)
                && !INTENT_NEED_ASSIST.equals(intent)
                && !INTENT_REJECT_UNKNOWN_SENDER.equals(intent)
                && !INTENT_UNKNOWN.equals(intent)) {
            return INTENT_UNKNOWN;
        }
        return intent;
    }

    private static String sceneJson(Scene scene) {
        return "{\"intent\":\"" + scene.intent()
                + "\",\"place\":\"" + nullToEmpty(scene.place())
                + "\",\"proxyWho\":\"" + nullToEmpty(scene.proxyWho())
                + "\",\"buyerName\":\"" + nullToEmpty(scene.buyerName()) + "\"}";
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

    private static String blank(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim() : fallback;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
