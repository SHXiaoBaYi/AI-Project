package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析客服常用物流跟单粘贴话术，例如：
 * {@code SO281A0902211948 吾悦店-精品 黎晶晶 13114096414 家门口@王秀茹 电话无人接听 请尽快联系取件冷冻储存}
 */
public final class OrderLogisticsUtteranceParser {

    private static final Pattern ORDER_NO = Pattern.compile("\\b(SO[A-Z0-9]{8,})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern MOBILE = Pattern.compile("(1\\d{10})(?:-(\\d{3,6}))?");
    private static final Pattern AT_STAFF = Pattern.compile("@([\\u4e00-\\u9fa5A-Za-z0-9_]{1,20})");
    private static final Pattern SIGNED = Pattern.compile("已签收");

    private OrderLogisticsUtteranceParser() {
    }

    public record Parsed(
            String orderNo,
            String shopOrChannel,
            String receiverName,
            String mobile,
            String mobileExt,
            String deliveryStatus,
            String placeHint,
            String staffName,
            String sceneHint,
            String raw
    ) {
        public boolean hasLookupKey() {
            return StringUtils.hasText(orderNo) || StringUtils.hasText(mobile);
        }
    }

    public static boolean looksLikeLogisticsUtterance(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String t = text.trim();
        if (ORDER_NO.matcher(t).find()) {
            return true;
        }
        return (t.contains("电话无人接听") || t.contains("联系取件") || t.contains("冷冻储存")
                || t.contains("已签收") || t.contains("拒收") || t.contains("代签"))
                && (MOBILE.matcher(t).find() || t.contains("@"));
    }

    public static List<Parsed> parseAll(String text) {
        List<Parsed> out = new ArrayList<>();
        if (!StringUtils.hasText(text)) {
            return out;
        }
        String normalized = text.replace('\u3000', ' ').trim();
        Matcher om = ORDER_NO.matcher(normalized);
        List<int[]> spans = new ArrayList<>();
        while (om.find()) {
            spans.add(new int[]{om.start(), om.end()});
        }
        if (spans.isEmpty()) {
            Parsed one = parseOne(normalized);
            if (one != null && one.hasLookupKey()) {
                out.add(one);
            }
            return out;
        }
        for (int i = 0; i < spans.size(); i++) {
            int start = spans.get(i)[0];
            int end = i + 1 < spans.size() ? spans.get(i + 1)[0] : normalized.length();
            String chunk = normalized.substring(start, end).trim()
                    .replaceAll("^[,，;；]+", "")
                    .replaceAll("[,，;；]+$", "")
                    .trim();
            Parsed one = parseOne(chunk);
            if (one != null) {
                out.add(one);
            }
        }
        return out;
    }

    public static Parsed parseOne(String chunk) {
        if (!StringUtils.hasText(chunk)) {
            return null;
        }
        String raw = chunk.trim();
        String orderNo = "";
        Matcher om = ORDER_NO.matcher(raw);
        if (om.find()) {
            orderNo = om.group(1).toUpperCase();
        }
        String staffName = "";
        Matcher am = AT_STAFF.matcher(raw);
        if (am.find()) {
            staffName = am.group(1);
        }
        String mobile = "";
        String mobileExt = "";
        Matcher mm = MOBILE.matcher(raw);
        if (mm.find()) {
            mobile = mm.group(1);
            mobileExt = mm.group(2) == null ? "" : mm.group(2);
        }
        String deliveryStatus = SIGNED.matcher(raw).find() ? "已签收" : "";

        String work = raw;
        if (StringUtils.hasText(orderNo)) {
            work = work.replaceFirst("(?i)" + Pattern.quote(orderNo), " ").trim();
        }
        if (StringUtils.hasText(mobile)) {
            work = work.replaceFirst(Pattern.quote(mobile) + (StringUtils.hasText(mobileExt) ? "-" + mobileExt : ""), " ");
        }
        work = AT_STAFF.matcher(work).replaceAll(" ");
        work = work.replace("已签收", " ").replaceAll("\\s+", " ").trim();

        String shopOrChannel = "";
        String receiverName = "";
        String placeHint = "";
        String sceneHint = "";

        // 场景提示：电话无人接听… / 拒收… / 代签…
        int sceneIdx = indexOfAny(work, "电话无人接听", "请尽快联系", "联系取件", "冷冻储存", "拒收", "代签", "放门口", "驿站");
        if (sceneIdx >= 0) {
            sceneHint = work.substring(sceneIdx).trim();
            work = work.substring(0, sceneIdx).trim();
        }

        List<String> tokens = tokenize(work);
        if (!tokens.isEmpty()) {
            // 第一段常为门店/渠道：吾悦店-精品 / 河北路店-精品 / 天猫
            shopOrChannel = tokens.get(0);
            tokens = tokens.subList(1, tokens.size());
        }
        if (!tokens.isEmpty() && looksLikePersonName(tokens.get(0))) {
            receiverName = tokens.get(0);
            tokens = tokens.subList(1, tokens.size());
        }
        if (!tokens.isEmpty()) {
            placeHint = String.join(" ", tokens).trim();
        }

        // 若姓名没识别到，尝试从原串中找「先生/女士」片段
        if (!StringUtils.hasText(receiverName)) {
            Matcher nm = Pattern.compile("([\\u4e00-\\u9fa5]{1,4}(?:先生|女士|小姐)?)").matcher(raw);
            while (nm.find()) {
                String cand = nm.group(1);
                if (cand.equals(staffName) || cand.contains("电话") || cand.contains("联系")) {
                    continue;
                }
                if (StringUtils.hasText(shopOrChannel) && shopOrChannel.contains(cand)) {
                    continue;
                }
                receiverName = cand;
                break;
            }
        }

        return new Parsed(orderNo, shopOrChannel, receiverName, mobile, mobileExt,
                deliveryStatus, placeHint, staffName, sceneHint, raw);
    }

    public static String toFacts(Parsed p) {
        if (p == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(p.orderNo())) {
            sb.append("订单号：").append(p.orderNo()).append('\n');
        }
        if (StringUtils.hasText(p.shopOrChannel())) {
            sb.append("门店/渠道：").append(p.shopOrChannel()).append('\n');
        }
        if (StringUtils.hasText(p.receiverName())) {
            sb.append("收件人：").append(p.receiverName()).append('\n');
        }
        if (StringUtils.hasText(p.mobile())) {
            sb.append("手机：").append(p.mobile());
            if (StringUtils.hasText(p.mobileExt())) {
                sb.append('-').append(p.mobileExt());
            }
            sb.append('\n');
        }
        if (StringUtils.hasText(p.deliveryStatus())) {
            sb.append("物流状态提示：").append(p.deliveryStatus()).append('\n');
        }
        if (StringUtils.hasText(p.placeHint())) {
            sb.append("放置/门牌提示：").append(p.placeHint()).append('\n');
        }
        if (StringUtils.hasText(p.staffName())) {
            sb.append("跟单客服：").append(p.staffName()).append('\n');
        }
        if (StringUtils.hasText(p.sceneHint())) {
            sb.append("现场话术：").append(p.sceneHint()).append('\n');
        }
        return sb.toString().trim();
    }

    private static List<String> tokenize(String work) {
        List<String> tokens = new ArrayList<>();
        if (!StringUtils.hasText(work)) {
            return tokens;
        }
        for (String t : work.split("\\s+")) {
            if (StringUtils.hasText(t)) {
                tokens.add(t.trim());
            }
        }
        return tokens;
    }

    private static boolean looksLikePersonName(String token) {
        if (!StringUtils.hasText(token)) {
            return false;
        }
        if (token.contains("店") || token.contains("天猫") || token.contains("京东") || token.contains("抖音")) {
            return false;
        }
        return token.matches("[\\u4e00-\\u9fa5]{2,4}(先生|女士|小姐)?");
    }

    private static int indexOfAny(String text, String... keys) {
        int best = -1;
        for (String k : keys) {
            int i = text.indexOf(k);
            if (i >= 0 && (best < 0 || i < best)) {
                best = i;
            }
        }
        return best;
    }
}
