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
    private static final Pattern ADDRESS_CHANGE = Pattern.compile(
            "地址\\s*(?:改成|改为|换成|修改为|更正为|变更为)\\s*[:：]?\\s*(.+)");
    private static final Pattern PHONE_CHANGE = Pattern.compile(
            "(?:电话|手机|手机号)\\s*(?:改成|改为|换成|修改为|更正为|变更为)\\s*[:：]?\\s*(1\\d{10})");
    private static final Pattern QTY_CHANGE = Pattern.compile(
            "数量\\s*(?:改成|改为|换成|修改为|更正为|变更为)\\s*[:：]?\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern PRODUCT_CHANGE = Pattern.compile(
            "(?:产品|商品|品名)\\s*(?:改成|改为|换成|修改为|更正为|变更为)\\s*[:：]?\\s*([^，,。\\n]+)");
    private static final Pattern NAME_CHANGE = Pattern.compile(
            "收件人\\s*(?:改成|改为|换成|修改为|更正为|变更为)\\s*[:：]?\\s*([^，,。\\n]+)");
    private static final Pattern REMARK_CHANGE = Pattern.compile(
            "备注\\s*(?:改成|改为|换成|修改为|更正为|变更为)\\s*[:：]?\\s*(.+)");

    private OrderWindowMerger() {
    }

    public static boolean looksLikeCorrection(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String t = text.trim();
        boolean verb = t.contains("改成") || t.contains("改为") || t.contains("换成")
                || t.contains("修改") || t.contains("更正") || t.contains("变更");
        if (!verb) {
            return false;
        }
        return t.contains("地址") || t.contains("电话") || t.contains("手机") || t.contains("产品")
                || t.contains("商品") || t.contains("数量") || t.contains("收件人") || t.contains("备注")
                || MOBILE.matcher(t).find();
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
            boolean fullOrder = body.contains("收件人") && (body.contains("地址") || body.contains("产品"));
            if (looksLikeCorrection(body) && !fullOrder) {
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

    private static void applyCorrection(List<OrderLine> current, String text) {
        List<OrderLine> targets = findTargets(current, text);
        if (targets.isEmpty()) {
            return;
        }
        Matcher address = ADDRESS_CHANGE.matcher(text);
        if (address.find()) {
            String value = address.group(1).trim();
            for (OrderLine line : targets) {
                line.setRawAddress(value);
            }
        }
        Matcher phone = PHONE_CHANGE.matcher(text);
        if (phone.find()) {
            String value = phone.group(1).trim();
            for (OrderLine line : targets) {
                line.setReceiverMobile(value);
            }
        }
        Matcher qty = QTY_CHANGE.matcher(text);
        if (qty.find()) {
            BigDecimal value = new BigDecimal(qty.group(1));
            for (OrderLine line : targets) {
                line.setQuantity(value);
            }
        }
        Matcher product = PRODUCT_CHANGE.matcher(text);
        if (product.find()) {
            String value = product.group(1).trim();
            for (OrderLine line : targets) {
                line.setProductName(value);
            }
        }
        Matcher name = NAME_CHANGE.matcher(text);
        if (name.find()) {
            String value = name.group(1).replaceAll("1\\d{10}", "").trim();
            if (StringUtils.hasText(value)) {
                for (OrderLine line : targets) {
                    line.setReceiverName(value);
                }
            }
        }
        Matcher remark = REMARK_CHANGE.matcher(text);
        if (remark.find()) {
            String value = remark.group(1).trim();
            for (OrderLine line : targets) {
                line.setRemark(value);
            }
        }
    }

    private static List<OrderLine> findTargets(List<OrderLine> current, String text) {
        List<OrderLine> byPhone = new ArrayList<>();
        Matcher mobile = MOBILE.matcher(text);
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
        return byName;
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
