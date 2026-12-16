package com.base.admin.robot.order;

import com.base.admin.service.AiChatService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * 群消息订单 AI 结构化：把员工粘贴的杂乱/标准订单文本解析为 {@link OrderBatch}。
 * 规则解析失败或不完整时启用；可用时优先补全产品行与地址原文。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTextAiAssist {

    private static final String SYSTEM = """
            你是私域下单群的订单结构化助手。把销售粘贴的订单文本解析为 JSON，不要编造原文没有的门牌、品名、手机号。
            硬性规则：
            1. 只输出一个 JSON 对象，不要 markdown，不要解释。
            2. 一个收件人多件商品 → 多条 lines，共用同一 receiver；序号 seq 从 1 起，同收件人多品用相同 seq。
            3. 地址保持原文（可含省市区分隔符），写入 rawAddress；不要擅自改写门牌。
            4. 数量原文有才写 quantity，没有就省略该字段，不要默认 1；单价/金额原文没有则省略字段。
            5. 无法识别任何收件人或产品时返回 {"ok":false,"reason":"..."}。
            成功格式：
            {"ok":true,"payTime":"","memberName":"","memberMobile":"","salesperson":"",
             "lines":[{"seq":1,"senderName":"","senderMobile":"","receiverName":"","receiverMobile":"",
             "rawAddress":"","productName":"","quantity":1,"unitPrice":null,"amount":null,"remark":""}]}
            """;

    private final AiChatService aiChatService;
    private final ObjectMapper objectMapper;

    public boolean available() {
        try {
            return aiChatService != null && aiChatService.isEnabled();
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * AI 解析订单文本；失败返回 empty（调用方回退规则解析）。
     */
    public Optional<OrderBatch> parse(String text) {
        if (!available() || !StringUtils.hasText(text)) {
            return Optional.empty();
        }
        try {
            String content = aiChatService.chat(SYSTEM, "请解析以下订单文本：\n" + text.trim(), null, 0.1);
            return parseResponse(content);
        } catch (Exception ex) {
            log.warn("order text AI parse failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    /** 供单测：解析模型 JSON。 */
    static Optional<OrderBatch> parseResponse(String content) {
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
            OrderBatch batch = new OrderBatch();
            batch.setPayTime(text(root, "payTime"));
            batch.setMemberName(text(root, "memberName"));
            batch.setMemberMobile(text(root, "memberMobile"));
            batch.setSalesperson(text(root, "salesperson"));
            JsonNode lines = root.path("lines");
            if (!lines.isArray() || lines.isEmpty()) {
                return Optional.empty();
            }
            int fallbackSeq = 0;
            for (JsonNode n : lines) {
                OrderLine line = new OrderLine();
                int seq = n.path("seq").asInt(0);
                if (seq <= 0) {
                    seq = ++fallbackSeq;
                } else {
                    fallbackSeq = Math.max(fallbackSeq, seq);
                }
                line.setSeq(seq);
                line.setSenderName(text(n, "senderName"));
                line.setSenderMobile(text(n, "senderMobile"));
                line.setReceiverName(text(n, "receiverName"));
                line.setReceiverMobile(text(n, "receiverMobile"));
                line.setRawAddress(text(n, "rawAddress"));
                if (!StringUtils.hasText(line.getRawAddress())) {
                    line.setRawAddress(text(n, "address"));
                }
                line.setProductName(text(n, "productName"));
                line.setOriginalProductName(line.getProductName());
                boolean quantityStated = n.has("quantity") && !n.get("quantity").isNull()
                        && StringUtils.hasText(n.get("quantity").asText());
                line.setQuantity(quantityStated ? decimal(n, "quantity", BigDecimal.ONE) : BigDecimal.ONE);
                line.setQuantityStated(quantityStated);
                line.setUnitPrice(nullableDecimal(n, "unitPrice"));
                line.setAmount(nullableDecimal(n, "amount"));
                line.setRemark(text(n, "remark"));
                line.setGoodsCode(text(n, "goodsCode"));
                if (!StringUtils.hasText(line.getReceiverName()) && !StringUtils.hasText(line.getRawAddress())
                        && !StringUtils.hasText(line.getProductName())) {
                    continue;
                }
                batch.getLines().add(line);
            }
            if (batch.getLines().isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(batch);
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

    private static String text(JsonNode root, String field) {
        String v = root.path(field).asText("");
        return v == null ? "" : v.trim();
    }

    private static BigDecimal decimal(JsonNode n, String field, BigDecimal def) {
        BigDecimal v = nullableDecimal(n, field);
        return v == null ? def : v;
    }

    private static BigDecimal nullableDecimal(JsonNode n, String field) {
        JsonNode node = n.get(field);
        if (node == null || node.isNull() || !StringUtils.hasText(node.asText())) {
            return null;
        }
        try {
            return new BigDecimal(node.asText().trim());
        } catch (Exception ex) {
            return null;
        }
    }

    /** 合并多段 AI/规则解析结果时用。 */
    static OrderBatch merge(List<OrderBatch> parts) {
        OrderBatch merged = new OrderBatch();
        int seqBase = 0;
        for (OrderBatch part : parts) {
            if (part == null) {
                continue;
            }
            if (StringUtils.hasText(part.getPayTime())) {
                merged.setPayTime(part.getPayTime());
            }
            if (StringUtils.hasText(part.getMemberName())) {
                merged.setMemberName(part.getMemberName());
            }
            if (StringUtils.hasText(part.getMemberMobile())) {
                merged.setMemberMobile(part.getMemberMobile());
            }
            if (StringUtils.hasText(part.getSalesperson())) {
                merged.setSalesperson(part.getSalesperson());
            }
            if (StringUtils.hasText(part.getFooterRemark())) {
                merged.setFooterRemark(part.getFooterRemark());
            }
            int maxSeq = 0;
            for (OrderLine line : part.getLines()) {
                OrderLine copy = copyLine(line);
                copy.setSeq(line.getSeq() + seqBase);
                maxSeq = Math.max(maxSeq, line.getSeq());
                merged.getLines().add(copy);
            }
            seqBase += Math.max(maxSeq, 0);
        }
        return merged;
    }

    private static OrderLine copyLine(OrderLine src) {
        OrderLine line = new OrderLine();
        line.setSeq(src.getSeq());
        line.setSenderName(src.getSenderName());
        line.setSenderMobile(src.getSenderMobile());
        line.setReceiverName(src.getReceiverName());
        line.setReceiverMobile(src.getReceiverMobile());
        line.setRawAddress(src.getRawAddress());
        line.setProductName(src.getProductName());
        line.setOriginalProductName(src.getOriginalProductName());
        line.setQuantity(src.getQuantity());
        line.setQuantityStated(src.isQuantityStated());
        line.setUnitPrice(src.getUnitPrice());
        line.setAmount(src.getAmount());
        line.setRemark(src.getRemark());
        line.setGoodsCode(src.getGoodsCode());
        line.setGoodsSpec(src.getGoodsSpec());
        return line;
    }

}
