package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 后台改正一条收集记录时，把同一条原文里对应收货人的姓名、电话、地址、商品和数量改掉。
 * 报单、审单、下载 ERP 读的是这些原文，只改列表行下次还会出旧数据。
 */
public final class OrderCollectedTextRewriter {

    private static final Pattern RECEIVER_HEAD = Pattern.compile("(?m)^收(?:件|货)人\\s*\\d*\\s*[:：].*$");
    private static final Pattern SENDER_HEAD = Pattern.compile("(?m)^((?:发件人|发货人|寄件人)\\s*[:：]\\s*)(.*)$");
    private static final Pattern PRODUCT_QTY = Pattern.compile("^(.+?)\\s*(\\d+(?:\\.\\d+)?)\\s*件\\s*$");
    private static final Pattern SALES_LINE = Pattern.compile("(?m)^(?:营业员|销售员)\\s*[:：]?\\s*(.*)$");
    private static final Pattern POINTS_LINE = Pattern.compile("(?m)^积分到?\\s*[:：]?\\s*(.*)$");

    private OrderCollectedTextRewriter() {
    }

    public record Snapshot(String senderName, String senderMobile, String receiverName, String receiverMobile,
                           String address, String productName, String quantity, String salesperson,
                           String memberName, String memberMobile, String remark) {
    }

    public static String rewrite(String content, Snapshot before, Snapshot after) {
        if (!StringUtils.hasText(content) || before == null || after == null || !mentions(content, before)) {
            return content;
        }
        String text = content.replace("\r\n", "\n").replace('\r', '\n');
        String rewritten = rewriteReceivers(text, before, after);
        rewritten = rewriteSender(rewritten, before, after);
        rewritten = rewriteSales(rewritten, before, after);
        rewritten = rewritePoints(rewritten, before, after);
        return rewritten;
    }

    static boolean mentions(String content, Snapshot before) {
        String phone = digits(before.receiverMobile());
        if (phone.length() >= 7 && content.contains(phone)) {
            return true;
        }
        return StringUtils.hasText(before.receiverName()) && content.contains(before.receiverName().trim());
    }

    private static String rewriteReceivers(String text, Snapshot before, Snapshot after) {
        Matcher matcher = RECEIVER_HEAD.matcher(text);
        List<Integer> starts = new ArrayList<>();
        while (matcher.find()) {
            starts.add(matcher.start());
        }
        if (starts.isEmpty()) {
            return rewriteFlat(text, before, after);
        }
        StringBuilder out = new StringBuilder(text.substring(0, starts.get(0)));
        for (int i = 0; i < starts.size(); i++) {
            int from = starts.get(i);
            int to = i + 1 < starts.size() ? starts.get(i + 1) : text.length();
            String section = text.substring(from, to);
            out.append(sectionMatches(section, before) ? rewriteSection(section, before, after) : section);
        }
        return out.toString();
    }

    private static boolean sectionMatches(String section, Snapshot before) {
        String head = section.split("\n", 2)[0];
        String phone = digits(before.receiverMobile());
        if (phone.length() >= 7 && head.contains(phone)) {
            return true;
        }
        return StringUtils.hasText(before.receiverName()) && head.contains(before.receiverName().trim());
    }

    private static String rewriteSection(String section, Snapshot before, Snapshot after) {
        boolean trailing = section.endsWith("\n");
        String[] lines = section.split("\n", -1);
        if (trailing && lines.length > 0 && lines[lines.length - 1].isEmpty()) {
            lines = Arrays.copyOf(lines, lines.length - 1);
        }
        if (lines.length == 0) {
            return section;
        }
        List<String> out = new ArrayList<>();
        Matcher head = Pattern.compile("^(收(?:件|货)人\\s*\\d*\\s*[:：]\\s*)(.*)$").matcher(lines[0].trim());
        out.add(head.matches()
                ? head.group(1) + nullToEmpty(after.receiverName()) + nullToEmpty(after.receiverMobile())
                : lines[0]);
        boolean addressDone = false;
        boolean productDone = false;
        boolean remarkDone = false;
        String oldProduct = nullToEmpty(before.productName());
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i] == null ? "" : lines[i].trim();
            if (!addressDone && StringUtils.hasText(after.address()) && out.size() == 1) {
                if (!line.startsWith("地址")) {
                    out.add("地址：" + after.address().trim());
                    addressDone = true;
                }
            }
            if (line.startsWith("地址")) {
                out.add("地址：" + nullToEmpty(after.address()));
                addressDone = true;
                continue;
            }
            if (!productDone && productLine(line, oldProduct)) {
                out.add(nullToEmpty(after.productName()) + " " + qty(after.quantity()) + "件");
                productDone = true;
                continue;
            }
            if (line.startsWith("备注")) {
                if (StringUtils.hasText(after.remark())) {
                    out.add("备注：" + after.remark().trim());
                }
                remarkDone = true;
                continue;
            }
            out.add(lines[i]);
        }
        if (!remarkDone && StringUtils.hasText(after.remark())
                && !nullToEmpty(before.remark()).equals(after.remark().trim())) {
            out.add("备注：" + after.remark().trim());
        }
        String joined = String.join("\n", out);
        return trailing ? joined + "\n" : joined;
    }

    private static boolean productLine(String line, String oldProduct) {
        if (!StringUtils.hasText(line) || line.startsWith("产品") || line.startsWith("营业员")
                || line.startsWith("积分") || line.startsWith("款已付") || line.startsWith("备注")) {
            return false;
        }
        Matcher qty = PRODUCT_QTY.matcher(line);
        String name = qty.matches() ? qty.group(1).trim() : line.trim();
        if (!StringUtils.hasText(oldProduct)) {
            return qty.matches();
        }
        return compact(name).equals(compact(oldProduct)) || compact(line).startsWith(compact(oldProduct));
    }

    private static String rewriteFlat(String text, Snapshot before, Snapshot after) {
        String out = text;
        String oldPhone = digits(before.receiverMobile());
        String newPhone = digits(after.receiverMobile());
        if (oldPhone.length() >= 7 && newPhone.length() >= 7 && !oldPhone.equals(newPhone)) {
            out = out.replace(oldPhone, newPhone);
        }
        if (StringUtils.hasText(before.receiverName()) && StringUtils.hasText(after.receiverName())
                && !before.receiverName().trim().equals(after.receiverName().trim())) {
            out = out.replace(before.receiverName().trim(), after.receiverName().trim());
        }
        if (StringUtils.hasText(before.address()) && before.address().trim().length() >= 6
                && StringUtils.hasText(after.address()) && out.contains(before.address().trim())) {
            out = out.replace(before.address().trim(), after.address().trim());
        }
        if (StringUtils.hasText(before.productName()) && StringUtils.hasText(after.productName())) {
            String pattern = Pattern.quote(before.productName().trim()) + "\\s*\\d+(?:\\.\\d+)?\\s*件";
            out = out.replaceFirst(pattern, Matcher.quoteReplacement(
                    after.productName().trim() + " " + qty(after.quantity()) + "件"));
        }
        return out;
    }

    private static String rewriteSender(String text, Snapshot before, Snapshot after) {
        if (same(before.senderName(), after.senderName()) && same(before.senderMobile(), after.senderMobile())) {
            return text;
        }
        Matcher matcher = SENDER_HEAD.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        String current = matcher.group(2) == null ? "" : matcher.group(2);
        if (!containsToken(current, before.senderName()) && !containsToken(current, digits(before.senderMobile()))) {
            return text;
        }
        String replaced = matcher.group(1) + nullToEmpty(after.senderName()) + nullToEmpty(after.senderMobile());
        return text.substring(0, matcher.start()) + replaced + text.substring(matcher.end());
    }

    private static String rewriteSales(String text, Snapshot before, Snapshot after) {
        if (same(before.salesperson(), after.salesperson())) {
            return text;
        }
        Matcher matcher = SALES_LINE.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        String current = matcher.group(1) == null ? "" : matcher.group(1).trim();
        if (StringUtils.hasText(before.salesperson()) && !current.contains(before.salesperson().trim())) {
            return text;
        }
        String replaced = StringUtils.hasText(after.salesperson())
                ? "营业员：" + after.salesperson().trim() : "";
        return text.substring(0, matcher.start()) + replaced + text.substring(matcher.end());
    }

    private static String rewritePoints(String text, Snapshot before, Snapshot after) {
        if (same(before.memberName(), after.memberName()) && same(before.memberMobile(), after.memberMobile())) {
            return text;
        }
        Matcher matcher = POINTS_LINE.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        String current = matcher.group(1) == null ? "" : matcher.group(1);
        String oldNo = digits(before.memberMobile());
        if (oldNo.length() >= 4 && !current.contains(oldNo)
                && !containsToken(current, before.memberName())) {
            return text;
        }
        String replaced = "积分到：" + nullToEmpty(after.memberName()) + nullToEmpty(after.memberMobile());
        return text.substring(0, matcher.start()) + replaced + text.substring(matcher.end());
    }

    private static boolean containsToken(String text, String token) {
        return StringUtils.hasText(token) && text != null && text.contains(token.trim());
    }

    private static boolean same(String left, String right) {
        return nullToEmpty(left).equals(nullToEmpty(right));
    }

    private static String qty(String quantity) {
        if (!StringUtils.hasText(quantity)) {
            return "1";
        }
        try {
            return new BigDecimal(quantity.trim()).stripTrailingZeros().toPlainString();
        } catch (Exception ex) {
            return quantity.trim();
        }
    }

    private static String compact(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "");
    }

    private static String digits(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        return text.replaceAll("\\D", "");
    }

    private static String nullToEmpty(String text) {
        return text == null ? "" : text.trim();
    }
}
