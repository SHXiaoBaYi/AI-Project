package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 汇总窗口内订单：不同收件人全部保留；同一收件人以最后一次完整订单为准；
 * 修改消息覆盖已记录订单中的对应字段。
 */
public final class OrderWindowMerger {

    private static final DateTimeFormatter COLLECTED_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Pattern MOBILE = Pattern.compile("(1\\d{10})");
    private static final String CHANGE = "(?:改成|改为|改成了|换成|修改为|修改成|更正为|变更为|改到|改为了)";
    private static final Pattern ADDRESS_CHANGE = Pattern.compile(
            "地址\\s*" + CHANGE + "\\s*[:：]?\\s*(.+)");
    private static final Pattern PHONE_CHANGE = Pattern.compile(
            "(?:电话|手机|手机号)\\s*" + CHANGE + "\\s*[:：]?\\s*(1\\d{10})");
    private static final Pattern QTY_CHANGE = Pattern.compile(
            "数量\\s*" + CHANGE + "\\s*[:：]?\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern PRODUCT_CHANGE = Pattern.compile(
            "(?:产品|商品|品名)\\s*" + CHANGE + "\\s*[:：]?\\s*([^，,。\\n]+)");
    private static final Pattern NAME_CHANGE = Pattern.compile(
            "收件人\\s*" + CHANGE + "\\s*[:：]?\\s*([^，,。\\n]+)");
    private static final Pattern REMARK_CHANGE = Pattern.compile(
            "备注\\s*" + CHANGE + "\\s*[:：]?\\s*(.+)");
    private static final Pattern PIECE_CHANGE = Pattern.compile(
            CHANGE + "\\s*[:：]?\\s*(\\d+(?:\\.\\d+)?)\\s*件");
    private static final Pattern ORDINAL_RECEIVER = Pattern.compile(
            "第\\s*([一二三四五六七八九十两\\d]+)\\s*个?\\s*收件人");
    private static final Pattern RECEIVER_LINE = Pattern.compile(
            "收件人\\s*\\d*\\s*[:：]\\s*([^\\n]+)");

    private OrderWindowMerger() {
    }

    public static boolean looksLikeCorrection(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String t = text.trim();
        boolean verb = t.contains("改成") || t.contains("改为") || t.contains("换成")
                || t.contains("修改") || t.contains("更正") || t.contains("变更") || t.contains("改到");
        if (!verb) {
            return false;
        }
        boolean named = t.contains("改单") || t.contains("改一下") || t.contains("改这一") || t.contains("改那");
        return named
                || t.contains("地址") || t.contains("电话") || t.contains("手机") || t.contains("产品")
                || t.contains("商品") || t.contains("数量") || t.contains("收件人") || t.contains("收货人")
                || t.contains("备注") || t.contains("之前") || t.contains("刚才") || t.contains("引用")
                || t.contains("这一单") || t.contains("这笔") || t.contains("那一单") || t.contains("件")
                || MOBILE.matcher(t).find();
    }

    /** 下单群 @ 后说明要取消哪一笔。单独一个「取消」是发货单草稿作废，不是取消已收录订单。 */
    public static boolean isCancelMessage(String text) {
        if (!StringUtils.hasText(text) || !hasCancelCommand(text)) {
            return false;
        }
        String body = text.trim();
        if (isCompleteOrder(body)) {
            return hasCancelCommand(body);
        }
        return true;
    }

    private static boolean isCompleteOrder(String body) {
        return body.contains("发件人") && (body.contains("收件人") || body.contains("收货人")) && body.contains("地址")
                && (body.contains("产品") || body.contains("件"));
    }

    private static boolean hasCancelCommand(String text) {
        String t = text == null ? "" : text.trim();
        if (t.contains("取消订单") || t.contains("作废订单") || t.contains("订单作废")
                || t.contains("取消这一单") || t.contains("取消这笔") || t.contains("取消该单")
                || t.contains("取消此单") || t.contains("这单取消") || t.contains("这笔取消")
                || t.contains("这单不要") || t.contains("这笔不要") || t.contains("不要这一单")
                || t.contains("不要这笔") || t.contains("那单取消") || t.contains("那一单取消")
                || t.contains("那笔取消")) {
            return true;
        }
        return t.matches("(?s).*取消[^\\n]{0,30}(订单|这一单|这笔|那一单|那笔|这单|该单|此单).*")
                || t.matches("(?s).*(订单|这一单|这笔|那一单|这单|该单)[^\\n]{0,8}取消.*")
                || t.matches("(?s).*作废[^\\n]{0,16}(订单|这一单|这笔).*")
                || t.matches("(?s).*取消[^\\n]{0,16}(收件人|收货人).*")
                || t.matches("(?s).*(收件人|收货人)[^\\n]{0,40}取消.*");
    }

    public static boolean isCorrectionMessage(String text) {
        if (!looksLikeCorrection(text)) {
            return false;
        }
        String body = text.trim();
        boolean completeOrder = body.contains("发件人") && body.contains("收件人") && body.contains("地址")
                && (body.contains("产品") || body.contains("件"));
        if (!completeOrder) {
            return true;
        }
        return containsQuotedOrder(body);
    }

    private static boolean containsQuotedOrder(String text) {
        return (text.contains("收件人") || text.contains("收货人")) && text.contains("地址")
                && (text.contains("改成") || text.contains("改为") || text.contains("换成")
                || text.contains("修改") || text.contains("改单") || text.contains("改一下"));
    }

    public static OrderBatch merge(List<String> texts, Function<String, OrderBatch> parser) {
        return merge(texts, null, parser);
    }

    /** collectedAt 与 texts 按下标对齐。有收录时间时写入订单行，供 ERP 支付时间列使用。 */
    public static OrderBatch merge(List<String> texts, List<LocalDateTime> collectedAt,
                                   Function<String, OrderBatch> parser) {
        List<OrderLine> current = new ArrayList<>();
        List<String> lastOrderIds = new ArrayList<>();
        OrderBatch footer = new OrderBatch();
        if (texts == null || parser == null) {
            return footer;
        }
        List<Integer> order = collectionOrder(texts.size(), collectedAt);
        for (int pos = 0; pos < order.size(); pos++) {
            int i = order.get(pos);
            String text = texts.get(i);
            if (!StringUtils.hasText(text)) {
                continue;
            }
            String body = text.trim();
            LocalDateTime at = collectedAt != null && i < collectedAt.size() ? collectedAt.get(i) : null;
            if (body.startsWith(OrderCorrectionAiAssist.MARK)) {
                applyInstruction(current, body.substring(OrderCorrectionAiAssist.MARK.length()), lastOrderIds);
                continue;
            }
            if (isCancelMessage(body)) {
                applyCancel(current, body, lastOrderIds);
                continue;
            }
            if (isCorrectionMessage(body)) {
                applyCorrection(current, body, lastOrderIds);
                continue;
            }
            OrderBatch part = parser.apply(body);
            if (part == null || part.getLines().isEmpty()) {
                if (looksLikeCorrection(body)) {
                    applyCorrection(current, body, lastOrderIds);
                }
                continue;
            }
            copyFooter(footer, part);
            stampCollectedAt(part, at);
            stampMember(part);
            lastOrderIds.clear();
            for (OrderLine line : part.getLines()) {
                String id = identity(line);
                if (!lastOrderIds.contains(id)) {
                    lastOrderIds.add(id);
                }
                int idx = findSameOrder(current, line);
                if (idx >= 0) {
                    line.setCollectedAt(earlierCollectedAt(current.get(idx).getCollectedAt(), line.getCollectedAt()));
                    current.set(idx, line);
                } else {
                    current.add(line);
                }
            }
        }
        current.sort(Comparator.comparing((OrderLine line) -> {
            String at = line == null ? "" : nullToEmpty(line.getCollectedAt());
            return at.isEmpty() ? "\uFFFF" : at;
        }));
        int seq = 1;
        for (OrderLine line : current) {
            line.setSeq(seq++);
            footer.getLines().add(line);
        }
        return footer;
    }

    /** 每条订单自带会员。下载 ERP 不能拿时间段里最后一单的会员套到全部行上。 */
    private static void stampMember(OrderBatch part) {
        if (part == null || part.getLines() == null) {
            return;
        }
        String memberName = nullToEmpty(part.getMemberName());
        String memberMobile = nullToEmpty(part.getMemberMobile());
        for (OrderLine line : part.getLines()) {
            if (line == null) {
                continue;
            }
            if (!StringUtils.hasText(line.getMemberName()) && StringUtils.hasText(memberName)) {
                line.setMemberName(memberName);
            }
            if (!StringUtils.hasText(line.getBuyerNick()) && StringUtils.hasText(memberMobile)) {
                line.setBuyerNick(memberMobile);
            }
            OrderTextParser.fillSenderAsMember(line);
        }
    }

    private static void stampCollectedAt(OrderBatch part, LocalDateTime at) {
        if (part == null || at == null) {
            return;
        }
        String formatted = at.format(COLLECTED_AT);
        for (OrderLine line : part.getLines()) {
            if (line != null) {
                line.setCollectedAt(formatted);
            }
        }
    }

    /** 先按收录时间处理，同一时间保持原来的先后。没有时间的放在最后。 */
    private static List<Integer> collectionOrder(int size, List<LocalDateTime> collectedAt) {
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            order.add(i);
        }
        order.sort((a, b) -> {
            LocalDateTime ta = collectedAt != null && a < collectedAt.size() ? collectedAt.get(a) : null;
            LocalDateTime tb = collectedAt != null && b < collectedAt.size() ? collectedAt.get(b) : null;
            if (ta == null && tb == null) {
                return Integer.compare(a, b);
            }
            if (ta == null) {
                return 1;
            }
            if (tb == null) {
                return -1;
            }
            int byTime = ta.compareTo(tb);
            return byTime != 0 ? byTime : Integer.compare(a, b);
        });
        return order;
    }

    /** 同一笔被后面的消息改过时，ERP 仍按最早的收录时间排。 */
    private static String earlierCollectedAt(String kept, String incoming) {
        if (!StringUtils.hasText(kept)) {
            return incoming == null ? "" : incoming;
        }
        if (!StringUtils.hasText(incoming)) {
            return kept;
        }
        return kept.compareTo(incoming) <= 0 ? kept : incoming;
    }

    /**
     * 同一收件人、同一商品视为同一笔：后来的完整订单覆盖地址、数量等字段。
     * 同一收件人的不同商品分别保留。
     */
    private static int findSameOrder(List<OrderLine> current, OrderLine incoming) {
        String id = identity(incoming);
        String product = nullToEmpty(incoming.getProductName());
        for (int i = 0; i < current.size(); i++) {
            OrderLine line = current.get(i);
            if (!id.equals(identity(line))) {
                continue;
            }
            if (product.equals(nullToEmpty(line.getProductName()))) {
                return i;
            }
        }
        if (!StringUtils.hasText(incoming.getReceiverName())) {
            return -1;
        }
        int found = -1;
        int hits = 0;
        for (int i = 0; i < current.size(); i++) {
            OrderLine line = current.get(i);
            if (incoming.getReceiverName().equals(line.getReceiverName())
                    && product.equals(nullToEmpty(line.getProductName()))) {
                found = i;
                hits++;
            }
        }
        return hits == 1 ? found : -1;
    }

    static String identity(OrderLine line) {
        if (line == null) {
            return "";
        }
        if (StringUtils.hasText(line.getReceiverMobile())) {
            return "m:" + line.getReceiverMobile().trim();
        }
        return "n:" + nullToEmpty(line.getReceiverName()) + "|" + nullToEmpty(line.getRawAddress());
    }

    public record CorrectionReply(boolean applied, String message) {
    }

    /** 对照当前已记录订单，生成修改结果说明。 */
    public static CorrectionReply previewCorrection(List<String> before, String message, Function<String, OrderBatch> parser) {
        List<OrderLine> current = new ArrayList<>();
        OrderBatch merged = merge(before, parser);
        current.addAll(merged.getLines());
        if (current.isEmpty()) {
            return new CorrectionReply(false, "没有找到要修改的已记录订单，请说明收件人或引用原订单消息后再改。");
        }
        List<String> changed = applyCorrection(current, message == null ? "" : message.trim(), lastOrderIds(before, parser));
        if (changed.isEmpty()) {
            return new CorrectionReply(false, "没有找到要修改的已记录订单，请说明收件人或引用原订单消息后再改。");
        }
        return new CorrectionReply(true, String.join("；", changed) + "。出表请 @我 发送「生成发货单」。");
    }

    /** 按 AI 给出的修改指令更新已记录订单，并返回改动说明。 */
    public static CorrectionReply applyInstruction(List<OrderLine> current, String json, List<String> lastOrderIds) {
        List<String> changed = applyInstructionChanges(current, json, lastOrderIds);
        if (changed.isEmpty()) {
            return new CorrectionReply(false, "没有找到要修改的已记录订单，请说明收件人或引用原订单消息后再改。");
        }
        return new CorrectionReply(true, String.join("；", changed) + "。出表请 @我 发送「生成发货单」。");
    }

    public static List<OrderLine> snapshot(List<String> before, Function<String, OrderBatch> parser) {
        return new ArrayList<>(merge(before, parser).getLines());
    }

    public static List<String> latestOrderIds(List<String> before, Function<String, OrderBatch> parser) {
        return lastOrderIds(before, parser);
    }

    /** 根据 AI 意图选出要改的订单行。 */
    public static List<OrderLine> selectTargets(List<OrderLine> current, OrderCorrectionAiAssist.Intent intent,
                                                List<String> lastOrderIds) {
        List<OrderLine> out = new ArrayList<>();
        if (current == null || current.isEmpty() || intent == null) {
            return out;
        }
        if (StringUtils.hasText(intent.receiverMobile())) {
            for (OrderLine line : current) {
                if (intent.receiverMobile().equals(line.getReceiverMobile())) {
                    out.add(line);
                }
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        if (StringUtils.hasText(intent.receiverName())) {
            for (OrderLine line : current) {
                if (intent.receiverName().equals(line.getReceiverName())) {
                    out.add(line);
                }
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        List<String> ids = lastOrderIds == null ? List.of() : lastOrderIds;
        if (intent.receiverIndex() > 0 && intent.receiverIndex() <= ids.size()) {
            String id = ids.get(intent.receiverIndex() - 1);
            for (OrderLine line : current) {
                if (id.equals(identity(line))) {
                    out.add(line);
                }
            }
            return out;
        }
        boolean senderChange = intent.wholeOrder() || intent.changes().stream()
                .anyMatch(c -> "senderName".equals(c.field()) || "senderMobile".equals(c.field()));
        if (!ids.isEmpty() && (senderChange || ids.size() == 1 || intent.receiverIndex() <= 0)) {
            for (OrderLine line : current) {
                if (ids.contains(identity(line))) {
                    out.add(line);
                }
            }
            if (!out.isEmpty() && (senderChange || ids.size() == 1 || current.stream()
                    .map(OrderWindowMerger::identity).distinct().count() == 1)) {
                return out;
            }
            if (!out.isEmpty() && senderChange) {
                return out;
            }
            if (ids.size() == 1) {
                return out;
            }
            if (!out.isEmpty() && intent.receiverIndex() <= 0 && ids.size() > 1 && !senderChange) {
                // 引用内容只有一笔订单、且未指定收件人时，改这一笔订单的对应信息。
                return out;
            }
        }
        if (current.stream().map(OrderWindowMerger::identity).distinct().count() == 1) {
            return new ArrayList<>(current);
        }
        return out;
    }

    private static List<String> applyInstructionChanges(List<OrderLine> current, String json, List<String> lastOrderIds) {
        List<String> changed = new ArrayList<>();
        if (!StringUtils.hasText(json) || current == null) {
            return changed;
        }
        try {
            var root = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json.trim());
            List<OrderLine> targets = new ArrayList<>();
            var targetsNode = root.path("targets");
            if (targetsNode.isArray()) {
                for (var t : targetsNode) {
                    String mobile = t.path("receiverMobile").asText("");
                    String name = t.path("receiverName").asText("");
                    for (OrderLine line : current) {
                        if (targets.contains(line)) {
                            continue;
                        }
                        if (StringUtils.hasText(mobile) && mobile.equals(line.getReceiverMobile())) {
                            targets.add(line);
                        } else if (!StringUtils.hasText(mobile) && StringUtils.hasText(name)
                                && name.equals(line.getReceiverName())) {
                            targets.add(line);
                        }
                    }
                }
            }
            if (targets.isEmpty() && lastOrderIds != null) {
                for (OrderLine line : current) {
                    if (lastOrderIds.contains(identity(line))) {
                        targets.add(line);
                    }
                }
            }
            if (targets.isEmpty()) {
                return changed;
            }
            var changes = root.path("changes");
            if (!changes.isArray()) {
                return changed;
            }
            for (var c : changes) {
                String field = c.path("field").asText("");
                String value = c.path("value").asText("").trim();
                if (!StringUtils.hasText(value)) {
                    continue;
                }
                switch (field) {
                    case "address" -> {
                        for (OrderLine line : targets) {
                            line.setRawAddress(value);
                            line.setFullAddress(value);
                        }
                        changed.add("地址改成了" + value);
                    }
                    case "receiverName" -> {
                        String name = value.replaceAll("1\\d{10}", "").trim();
                        for (OrderLine line : targets) {
                            line.setReceiverName(StringUtils.hasText(name) ? name : value);
                        }
                        changed.add("收件人改成了" + value);
                    }
                    case "receiverMobile" -> {
                        String phone = digitsMobile(value);
                        for (OrderLine line : targets) {
                            line.setReceiverMobile(phone);
                        }
                        changed.add("手机改成了" + phone);
                    }
                    case "senderName" -> {
                        for (OrderLine line : targets) {
                            line.setSenderName(value.replaceAll("1\\d{10}", "").trim());
                        }
                        changed.add("发件人改成了" + value);
                    }
                    case "senderMobile" -> {
                        String phone = digitsMobile(value);
                        for (OrderLine line : targets) {
                            line.setSenderMobile(phone);
                        }
                        changed.add("发件人手机改成了" + phone);
                    }
                    case "quantity" -> {
                        String num = value.replaceAll("[^0-9.]", "");
                        if (StringUtils.hasText(num)) {
                            java.math.BigDecimal qty = new java.math.BigDecimal(num);
                            for (OrderLine line : targets) {
                                line.setQuantity(qty);
                            }
                            changed.add("数量改成了" + num + "件");
                        }
                    }
                    case "productName" -> {
                        for (OrderLine line : targets) {
                            line.setProductName(value);
                        }
                        changed.add("商品改成了" + value);
                    }
                    case "remark" -> {
                        for (OrderLine line : targets) {
                            line.setRemark(value);
                        }
                        changed.add("备注改成了" + value);
                    }
                    default -> {
                    }
                }
            }
        } catch (Exception ignored) {
            return changed;
        }
        return changed;
    }

    private static String digitsMobile(String value) {
        Matcher m = MOBILE.matcher(value == null ? "" : value);
        return m.find() ? m.group(1) : value.trim();
    }

    private static List<String> lastOrderIds(List<String> before, Function<String, OrderBatch> parser) {
        List<String> ids = new ArrayList<>();
        if (before == null || parser == null) {
            return ids;
        }
        for (String text : before) {
            if (!StringUtils.hasText(text) || isCorrectionMessage(text)) {
                continue;
            }
            OrderBatch part = parser.apply(text.trim());
            if (part == null || part.getLines().isEmpty()) {
                continue;
            }
            ids.clear();
            for (OrderLine line : part.getLines()) {
                String id = identity(line);
                if (!ids.contains(id)) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }

    private static List<String> applyCancel(List<OrderLine> current, String text, List<String> lastOrderIds) {
        List<String> changed = new ArrayList<>();
        if (current == null || current.isEmpty()) {
            return changed;
        }
        List<OrderLine> targets = new ArrayList<>(findTargets(current, text, lastOrderIds));
        List<OrderLine> named = new ArrayList<>();
        for (OrderLine line : targets) {
            if (StringUtils.hasText(line.getProductName()) && text.contains(line.getProductName())) {
                named.add(line);
            }
        }
        if (!named.isEmpty()) {
            targets = named;
        }
        if (targets.isEmpty()) {
            return changed;
        }
        current.removeAll(targets);
        for (OrderLine line : targets) {
            String who = StringUtils.hasText(line.getReceiverName()) ? line.getReceiverName().trim() : "该收件人";
            String product = StringUtils.hasText(line.getProductName()) ? line.getProductName().trim() : "";
            changed.add("已取消" + who + (product.isEmpty() ? "" : "的" + product));
        }
        return changed;
    }

    private static List<String> applyCorrection(List<OrderLine> current, String text, List<String> lastOrderIds) {
        List<String> changed = new ArrayList<>();
        List<OrderLine> targets = findTargets(current, text, lastOrderIds);
        if (targets.isEmpty()) {
            return changed;
        }
        String clause = correctionClause(text);
        Matcher pieces = PIECE_CHANGE.matcher(text);
        if (pieces.find()) {
            BigDecimal value = new BigDecimal(pieces.group(1));
            for (OrderLine line : targets) {
                line.setQuantity(value);
            }
            changed.add("数量改成了" + pieces.group(1) + "件");
        }
        Matcher address = ADDRESS_CHANGE.matcher(clause);
        if (address.find()) {
            String value = address.group(1).trim();
            for (OrderLine line : targets) {
                line.setRawAddress(value);
                line.setFullAddress(value);
            }
            changed.add("地址改成了" + value);
        }
        Matcher phone = PHONE_CHANGE.matcher(clause);
        if (phone.find()) {
            String value = phone.group(1).trim();
            for (OrderLine line : targets) {
                line.setReceiverMobile(value);
            }
            changed.add("手机改成了" + value);
        }
        Matcher qty = QTY_CHANGE.matcher(clause);
        if (qty.find()) {
            BigDecimal value = new BigDecimal(qty.group(1));
            for (OrderLine line : targets) {
                line.setQuantity(value);
            }
            changed.add("数量改成了" + qty.group(1));
        }
        Matcher product = PRODUCT_CHANGE.matcher(clause);
        if (product.find() && changed.stream().noneMatch(s -> s.startsWith("数量改成了"))) {
            String value = product.group(1).trim();
            for (OrderLine line : targets) {
                line.setProductName(value);
            }
            changed.add("商品改成了" + value);
        }
        Matcher name = NAME_CHANGE.matcher(clause);
        if (name.find()) {
            String value = name.group(1).replaceAll("1\\d{10}", "").trim();
            if (StringUtils.hasText(value)) {
                for (OrderLine line : targets) {
                    line.setReceiverName(value);
                }
                changed.add("收件人改成了" + value);
            }
        }
        Matcher remark = REMARK_CHANGE.matcher(clause);
        if (remark.find()) {
            String value = remark.group(1).trim();
            for (OrderLine line : targets) {
                line.setRemark(value);
            }
            changed.add("备注改成了" + value);
        }
        return changed;
    }

    private static String textBeforeChange(String text) {
        int idx = text.length();
        for (String key : List.of("改成", "改为", "换成", "修改", "更正", "变更", "改到")) {
            int at = text.indexOf(key);
            if (at >= 0) {
                idx = Math.min(idx, at);
            }
        }
        return text.substring(0, idx);
    }

    /** 引用原订单时，只在修改语句里取新值，避免把原文地址当成修改结果。 */
    private static String correctionClause(String text) {
        int idx = -1;
        for (String key : List.of("改成", "改为", "换成", "修改", "更正", "变更", "改到")) {
            int at = text.indexOf(key);
            if (at >= 0 && (idx < 0 || at < idx)) {
                idx = at;
            }
        }
        if (idx < 0) {
            return text;
        }
        int start = Math.max(0, idx - 12);
        return text.substring(start);
    }

    private static List<OrderLine> findTargets(List<OrderLine> current, String text, List<String> lastOrderIds) {
        Integer ordinal = ordinalOf(text);
        String quoted = quotedOrderText(text);
        if (StringUtils.hasText(quoted)) {
            List<OrderLine> byQuote = matchQuoted(current, quoted);
            if (ordinal != null) {
                List<OrderLine> picked = pickOrdinal(byQuote.isEmpty() ? current : byQuote, quoted, ordinal, lastOrderIds);
                if (!picked.isEmpty()) {
                    return picked;
                }
            }
            if (!byQuote.isEmpty()) {
                return byQuote;
            }
        }
        if (ordinal != null) {
            List<OrderLine> picked = pickOrdinal(current, quoted, ordinal, lastOrderIds);
            if (!picked.isEmpty()) {
                return picked;
            }
        }
        List<OrderLine> byPhone = new ArrayList<>();
        Matcher mobile = MOBILE.matcher(textBeforeChange(text));
        List<String> phones = new ArrayList<>();
        while (mobile.find()) {
            phones.add(mobile.group(1));
        }
        if (!phones.isEmpty()) {
            for (OrderLine line : current) {
                if (phones.contains(line.getReceiverMobile()) || phones.contains(line.getSenderMobile())) {
                    if (phones.contains(line.getReceiverMobile())) {
                        byPhone.add(line);
                    }
                }
            }
            if (!byPhone.isEmpty()) {
                return byPhone;
            }
        }
        List<OrderLine> byName = new ArrayList<>();
        for (OrderLine line : current) {
            if (StringUtils.hasText(line.getReceiverName()) && text.contains(line.getReceiverName())) {
                byName.add(line);
            }
        }
        if (!byName.isEmpty()) {
            return byName;
        }
        boolean referPrevious = text.contains("之前") || text.contains("刚才") || text.contains("上一条")
                || text.contains("这条") || text.contains("这里") || text.contains("该订单") || text.contains("引用")
                || StringUtils.hasText(quoted);
        if (referPrevious && !current.isEmpty()) {
            String lastName = current.get(current.size() - 1).getReceiverName();
            String lastMobile = current.get(current.size() - 1).getReceiverMobile();
            List<OrderLine> latest = new ArrayList<>();
            for (OrderLine line : current) {
                if ((StringUtils.hasText(lastMobile) && lastMobile.equals(line.getReceiverMobile()))
                        || (!StringUtils.hasText(lastMobile) && lastName.equals(line.getReceiverName()))) {
                    latest.add(line);
                }
            }
            return latest;
        }
        long receivers = current.stream().map(OrderWindowMerger::identity).distinct().count();
        if (receivers == 1) {
            return new ArrayList<>(current);
        }
        return byName;
    }

    private static Integer ordinalOf(String text) {
        Matcher m = ORDINAL_RECEIVER.matcher(text == null ? "" : text);
        if (!m.find()) {
            return null;
        }
        return chineseNumber(m.group(1));
    }

    private static Integer chineseNumber(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String s = raw.trim();
        if (s.matches("\\d+")) {
            return Integer.parseInt(s);
        }
        return switch (s) {
            case "一" -> 1;
            case "二", "两" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "七" -> 7;
            case "八" -> 8;
            case "九" -> 9;
            case "十" -> 10;
            default -> null;
        };
    }

    private static List<OrderLine> pickOrdinal(List<OrderLine> current, String quoted, int ordinal,
                                               List<String> lastOrderIds) {
        List<OrderLine> out = new ArrayList<>();
        if (ordinal <= 0 || current == null || current.isEmpty()) {
            return out;
        }
        if (StringUtils.hasText(quoted)) {
            Matcher heads = RECEIVER_LINE.matcher(quoted);
            List<String> headsText = new ArrayList<>();
            while (heads.find()) {
                headsText.add(heads.group(1).trim());
            }
            if (ordinal <= headsText.size()) {
                String head = headsText.get(ordinal - 1);
                Matcher mobile = MOBILE.matcher(head);
                String phone = mobile.find() ? mobile.group(1) : "";
                String name = head.replaceAll("1\\d{10}", "").trim();
                for (OrderLine line : current) {
                    if ((StringUtils.hasText(phone) && phone.equals(line.getReceiverMobile()))
                            || (!StringUtils.hasText(phone) && StringUtils.hasText(name)
                            && name.equals(line.getReceiverName()))) {
                        out.add(line);
                    }
                }
                if (!out.isEmpty()) {
                    return out;
                }
            }
        }
        List<String> ids = lastOrderIds == null ? List.of() : lastOrderIds;
        if (ordinal <= ids.size()) {
            String id = ids.get(ordinal - 1);
            for (OrderLine line : current) {
                if (id.equals(identity(line))) {
                    out.add(line);
                }
            }
        }
        return out;
    }

    private static String quotedOrderText(String text) {
        if (!StringUtils.hasText(text) || !text.contains("收件人")) {
            return "";
        }
        int cut = text.length();
        for (String key : List.of("改成", "改为", "换成", "修改", "更正", "变更")) {
            int at = text.indexOf(key);
            if (at >= 0) {
                cut = Math.min(cut, at);
            }
        }
        String head = text.substring(0, cut);
        return head.contains("收件人") ? head : "";
    }

    private static List<OrderLine> matchQuoted(List<OrderLine> current, String quoted) {
        List<OrderLine> hits = new ArrayList<>();
        Matcher mobile = MOBILE.matcher(quoted);
        List<String> phones = new ArrayList<>();
        while (mobile.find()) {
            phones.add(mobile.group(1));
        }
        for (OrderLine line : current) {
            if (StringUtils.hasText(line.getReceiverMobile()) && phones.contains(line.getReceiverMobile())) {
                hits.add(line);
            }
        }
        if (!hits.isEmpty()) {
            return hits;
        }
        for (OrderLine line : current) {
            if (StringUtils.hasText(line.getReceiverName()) && quoted.contains(line.getReceiverName())) {
                hits.add(line);
            }
        }
        return hits;
    }

    private static void copyFooter(OrderBatch target, OrderBatch part) {
        if (StringUtils.hasText(part.getPayTime())) {
            target.setPayTime(part.getPayTime());
        }
        if (StringUtils.hasText(part.getMemberName())) {
            target.setMemberName(part.getMemberName());
        }
        if (StringUtils.hasText(part.getMemberMobile())) {
            target.setMemberMobile(part.getMemberMobile());
        }
        if (StringUtils.hasText(part.getSalesperson())) {
            target.setSalesperson(part.getSalesperson());
        }
        OrderRetailExtras.copy(part, target);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s.trim();
    }
}
