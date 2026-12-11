package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.math.BigDecimal;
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
        return t.contains("地址") || t.contains("电话") || t.contains("手机") || t.contains("产品")
                || t.contains("商品") || t.contains("数量") || t.contains("收件人") || t.contains("备注")
                || t.contains("之前") || t.contains("刚才") || t.contains("引用")
                || MOBILE.matcher(t).find();
    }

    public static boolean isCorrectionMessage(String text) {
        if (!looksLikeCorrection(text)) {
            return false;
        }
        String body = text.trim();
        boolean fullOrder = body.contains("收件人") && (body.contains("地址") || body.contains("产品"))
                && (body.contains("产品") || body.contains("件"));
        return !fullOrder || containsQuotedOrder(body);
    }

    private static boolean containsQuotedOrder(String text) {
        return text.contains("收件人") && text.contains("地址")
                && (text.contains("改成") || text.contains("改为") || text.contains("换成") || text.contains("修改"));
    }

    public static OrderBatch merge(List<String> texts, Function<String, OrderBatch> parser) {
        List<OrderLine> current = new ArrayList<>();
        OrderBatch footer = new OrderBatch();
        if (texts == null || parser == null) {
            return footer;
        }
        for (String text : texts) {
            if (!StringUtils.hasText(text)) {
                continue;
            }
            String body = text.trim();
            boolean fullOrder = body.contains("收件人") && (body.contains("地址") || body.contains("产品"))
                    && (body.contains("产品") || body.contains("件"));
            if (looksLikeCorrection(body) && (!fullOrder || containsQuotedOrder(body))) {
                applyCorrection(current, body);
                continue;
            }
            OrderBatch part = parser.apply(body);
            if (part == null || part.getLines().isEmpty()) {
                if (looksLikeCorrection(body)) {
                    applyCorrection(current, body);
                }
                continue;
            }
            copyFooter(footer, part);
            for (OrderLine line : part.getLines()) {
                int idx = findSameOrder(current, line);
                if (idx >= 0) {
                    current.set(idx, line);
                } else {
                    current.add(line);
                }
            }
        }
        int seq = 1;
        for (OrderLine line : current) {
            line.setSeq(seq++);
            footer.getLines().add(line);
        }
        return footer;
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
        List<String> changed = applyCorrection(current, message == null ? "" : message.trim());
        if (changed.isEmpty()) {
            return new CorrectionReply(false, "没有找到要修改的已记录订单，请说明收件人或引用原订单消息后再改。");
        }
        return new CorrectionReply(true, String.join("；", changed) + "。出表请 @我 发送「生成发货单」。");
    }

    private static List<String> applyCorrection(List<OrderLine> current, String text) {
        List<String> changed = new ArrayList<>();
        List<OrderLine> targets = findTargets(current, text);
        if (targets.isEmpty()) {
            return changed;
        }
        String clause = correctionClause(text);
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
        if (product.find()) {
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

    private static List<OrderLine> findTargets(List<OrderLine> current, String text) {
        String quoted = quotedOrderText(text);
        if (StringUtils.hasText(quoted)) {
            List<OrderLine> byQuote = matchQuoted(current, quoted);
            if (!byQuote.isEmpty()) {
                return byQuote;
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
                || text.contains("这条") || text.contains("该订单") || text.contains("引用")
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
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s.trim();
    }
}
