package com.base.admin.robot.order;

import com.base.admin.config.AiProperties;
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
 * 发货单文字先交给已配置的 DeepSeek，抽出订单字段，并判断散客还是大客户。
 * 地址和标准品名不在这里补，调用方拿到结构化结果后再补。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTextAiAssist {

    /** 订单正文只用系统里配置的 DeepSeek。 */
    private static final String TEXT_PROVIDER = AiProperties.PROVIDER_DEEPSEEK;

    private static final String SYSTEM = """
            你是发货单机器人的订单结构化助手。把销售发来的文字解析为 JSON。不要编造原文没有的门牌、品名、手机号。
            硬性规则：
            1. 只输出一个 JSON 对象，不要 markdown，不要解释。
            2. kind 只能是 retail 或 wholesale。retail 是散客：正文里写了发件人、收件人、地址、产品，通常一两个收货人。wholesale 是大客户：清单、表格、多名收货人，或没有「收件人」标签的名单。
            3. 一个收件人多件商品 → 多条 lines，共用同一收货人；序号 seq 从 1 起，同收件人多品用相同 seq。一条消息里有多段「发件人/收件人/地址/产品」，每一段都是一笔订单，必须全部写入 lines，不要只留第一笔。段与段之间的空行只是分隔。消息末尾单独的「款已付」「积分到」「营业员」作用于这整条消息的每一笔，写入批次字段，不要写成某一笔的备注。
            4. 地址保持原文，写入 rawAddress，不要改写门牌，也不要补省市区。品名不要带「产品：」「商品：」前缀。
            5. 数量原文有才写 quantity，没有就省略该字段，不要默认 1。单价、金额原文没有则省略。
            6. 带「积分」或「会员」的字段都是会员，写入 memberName、memberMobile，不要当成商品或备注。包括「积分」「积分到」「会员积分」「积分会员」「会员：姓名手机号」「扣款」「款扣肉票」「新办会员」「新办会员/积分」。原文标签是「积分」，或标签里有「新办会员」（包括「新办会员/积分」「新办会员/积分到」）时，回复保留原标签，不要改写成「积分到」，也不要吞掉「新办会员」。其他会员标签写入字段后不要再把原文那一行回一遍。新办会员后面是姓名加手机号，例如「新办会员：韦女士15309911525」「新办会员/积分到：徐中华13382276068」memberName 是姓名，memberMobile 是手机号。营业员、销售员写入 salesperson。款已付时间写入 payTime，回复按原文那一行，不要改写。不要把新办会员写进 payTime。
            7. 「提货：姓名手机号；剩余N件」「自提」「取货」是提货人和库存剩余，不是商品，剩余件数也不是订单数量。商品和数量只认产品下面的品名和件数。不要把提货行写入 lines。「寄存」「扣卡」「对公支付」「现金」同样不是商品，不要写入 lines，也不要编造原文没有的这些信息。
            8. 无法识别任何收件人或产品时返回 {"ok":false,"reason":"..."}。
            成功格式：
            {"ok":true,"kind":"retail","payTime":"","memberName":"","memberMobile":"","salesperson":"",
             "lines":[{"seq":1,"senderName":"","senderMobile":"","receiverName":"","receiverMobile":"",
             "rawAddress":"","productName":"","quantity":1,"unitPrice":null,"amount":null,"remark":""}]}
            """;

    static String systemPrompt() {
        return SYSTEM;
    }

    private final AiChatService aiChatService;
    private final ObjectMapper objectMapper;

    public boolean available() {
        try {
            return aiChatService != null && aiChatService.isProviderConfigured(TEXT_PROVIDER);
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 用 DeepSeek 解析订单文字。失败返回 empty，调用方再走规则。
     */
    public Optional<OrderBatch> parse(String text) {
        if (!available() || !StringUtils.hasText(text)) {
            return Optional.empty();
        }
        try {
            String content = aiChatService.chat(SYSTEM, "请解析以下订单文字，并判断是散客还是大客户：\n" + text.trim(),
                    TEXT_PROVIDER, 0.1);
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
            batch.setCustomerKind(normalizeKind(text(root, "kind")));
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
                if (OrderRetailExtras.isExtra(line.getProductName())) {
                    continue;
                }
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

    static String normalizeKind(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String kind = raw.trim().toLowerCase();
        if ("retail".equals(kind) || "散客".equals(raw.trim())) {
            return "retail";
        }
        if ("wholesale".equals(kind) || "大客户".equals(raw.trim()) || "batch".equals(kind)) {
            return "wholesale";
        }
        return "";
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
            if (StringUtils.hasText(part.getCustomerKind())) {
                merged.setCustomerKind(part.getCustomerKind());
            }
            if (StringUtils.hasText(part.getFooterRemark())) {
                merged.setFooterRemark(part.getFooterRemark());
            }
            OrderRetailExtras.copy(part, merged);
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
