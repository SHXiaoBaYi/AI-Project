package com.base.admin.robot.order;

import com.base.admin.service.AiChatService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 先用 AI 判断用户是不是在改已记录订单，再给出要改的字段和目标收件人。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderCorrectionAiAssist {

    public static final String MARK = "【订单修改】";

    private static final String SYSTEM = """
            你是下单群的订单修改意图分析助手。根据用户这句话、可能引用的原订单，以及当前已记录订单，判断用户要做什么。
            不要要求用户使用固定说法。改地址、收件人、手机号、发件人、发件人手机、商品、数量、备注，都算修改。
            如果引用或当前上下文里只有一笔订单，用户直接说把这个订单的某项信息改掉，也算修改这一笔。
            如果一笔订单有多个收件人，而用户指定了第几个收件人或某个收件人，只改对应收件人。
            改发件人或发件人手机时，作用于这一笔订单的全部收件人。
            只输出一个 JSON 对象，不要 markdown，不要解释。
            用户是在提交一笔新订单时：{"intent":"new_order"}
            用户不是在改订单时：{"intent":"other"}
            用户是在修改已记录订单时：
            {"intent":"correct","receiverIndex":0,"receiverName":"","receiverMobile":"","wholeOrder":false,
             "changes":[{"field":"address","value":""}]}
            field 只能是 address、receiverName、receiverMobile、senderName、senderMobile、quantity、productName、remark。
            receiverIndex 从 1 开始；没有指定第几个收件人时填 0。
            修改发件人信息时 wholeOrder 为 true。
            不要编造用户没有给出的新值。
            """;

    private final AiChatService aiChatService;
    private final ObjectMapper objectMapper;

    public record Change(String field, String value) {
    }

    public record Intent(String intent, int receiverIndex, String receiverName, String receiverMobile,
                         boolean wholeOrder, List<Change> changes) {
        public boolean correct() {
            return "correct".equals(intent) && changes != null && !changes.isEmpty();
        }
    }

    public boolean available() {
        try {
            return aiChatService != null && aiChatService.isEnabled();
        } catch (Exception ex) {
            return false;
        }
    }

    public Optional<Intent> analyze(String message, List<OrderLine> recorded) {
        if (!available() || !StringUtils.hasText(message)) {
            return Optional.empty();
        }
        try {
            String content = aiChatService.chat(SYSTEM, prompt(message, recorded), null, 0.1);
            return parseResponse(content);
        } catch (Exception ex) {
            log.warn("order correction AI failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    static Optional<Intent> parseResponse(String content) {
        if (!StringUtils.hasText(content)) {
            return Optional.empty();
        }
        String json = extractJson(content);
        try {
            JsonNode root = new ObjectMapper().readTree(json);
            if (root == null || !root.has("intent")) {
                return Optional.empty();
            }
            String intent = root.path("intent").asText("");
            List<Change> changes = new ArrayList<>();
            JsonNode arr = root.path("changes");
            if (arr.isArray()) {
                for (JsonNode n : arr) {
                    String field = n.path("field").asText("").trim();
                    String value = n.path("value").asText("").trim();
                    if (StringUtils.hasText(field) && StringUtils.hasText(value)) {
                        changes.add(new Change(field, value));
                    }
                }
            }
            return Optional.of(new Intent(
                    intent,
                    root.path("receiverIndex").asInt(0),
                    root.path("receiverName").asText(""),
                    root.path("receiverMobile").asText(""),
                    root.path("wholeOrder").asBoolean(false),
                    changes));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    /** 把 AI 结果和当时选定的收件人写成后续汇总能直接执行的修改指令。 */
    public String toInstruction(Intent intent, List<OrderLine> targets) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("wholeOrder", intent.wholeOrder());
        ArrayNode targetArr = root.putArray("targets");
        if (targets != null) {
            for (OrderLine line : targets) {
                ObjectNode t = targetArr.addObject();
                t.put("receiverName", line.getReceiverName() == null ? "" : line.getReceiverName());
                t.put("receiverMobile", line.getReceiverMobile() == null ? "" : line.getReceiverMobile());
            }
        }
        ArrayNode changes = root.putArray("changes");
        for (Change change : intent.changes()) {
            ObjectNode c = changes.addObject();
            c.put("field", change.field());
            c.put("value", change.value());
        }
        return MARK + root;
    }

    private static String prompt(String message, List<OrderLine> recorded) {
        StringBuilder sb = new StringBuilder();
        sb.append("用户消息：\n").append(message.trim()).append("\n\n当前已记录订单：\n");
        if (recorded == null || recorded.isEmpty()) {
            sb.append("（无）\n");
        } else {
            int i = 1;
            for (OrderLine line : recorded) {
                sb.append(i++).append(". 发件人=").append(nullToEmpty(line.getSenderName()))
                        .append(" 发件人手机=").append(nullToEmpty(line.getSenderMobile()))
                        .append(" 收件人=").append(nullToEmpty(line.getReceiverName()))
                        .append(" 收件人手机=").append(nullToEmpty(line.getReceiverMobile()))
                        .append(" 地址=").append(nullToEmpty(line.getRawAddress()))
                        .append(" 商品=").append(nullToEmpty(line.getProductName()))
                        .append(" 数量=").append(line.getQuantity())
                        .append('\n');
            }
        }
        return sb.toString();
    }

    private static String extractJson(String content) {
        String s = content.trim();
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return s.substring(start, end + 1);
        }
        return s;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
