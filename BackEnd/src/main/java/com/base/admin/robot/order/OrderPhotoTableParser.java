package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 表格截图转写后的一行：地址、姓名电话、商品、单独或送、数量。
 * 单独表示这一行里每种商品各 1 件；送仍是订单，数量看末尾数字或「N盒」。
 */
final class OrderPhotoTableParser {

    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1\\d{10})");
    private static final String PLACE = "省市区县乡镇村路街巷道号室楼栋幢单元层期苑园城家园派口铺店场校所馆组元";

    private OrderPhotoTableParser() {
    }

    static OrderBatch parse(String text) {
        OrderBatch batch = new OrderBatch();
        if (!StringUtils.hasText(text) || text.contains("收件人")) {
            return batch;
        }
        int seq = 0;
        for (String raw : text.replace("\r\n", "\n").split("\n")) {
            String line = raw == null ? "" : raw.trim();
            if (!StringUtils.hasText(line) || line.startsWith("文件名")) {
                continue;
            }
            List<OrderLine> rows = emit(line, ++seq);
            if (rows.isEmpty()) {
                seq--;
                continue;
            }
            batch.getLines().addAll(rows);
        }
        return batch;
    }

    private static List<OrderLine> emit(String line, int seq) {
        Matcher phone = PHONE.matcher(line);
        if (!phone.find()) {
            return List.of();
        }
        String before = line.substring(0, phone.start());
        String after = line.substring(phone.end());
        String compact = before.replaceAll("\\s+", "");
        String name = nameBeforePhone(compact);
        if (!StringUtils.hasText(name)) {
            return List.of();
        }
        String address = compact.substring(0, compact.length() - name.length());
        address = address.replaceAll("^[0-9]+[、.．]", "");
        if (!addressLike(address)) {
            return List.of();
        }
        boolean gift = after.contains("送");
        String tail = after.replace("单独", " ").replace("送", " ").trim();
        Integer rowQty = null;
        Matcher endQty = Pattern.compile("(\\d+)\\s*$").matcher(tail);
        if (endQty.find()) {
            rowQty = Integer.parseInt(endQty.group(1));
            tail = tail.substring(0, endQty.start()).trim();
        }
        List<String> tokens = new ArrayList<>();
        for (String token : tail.split("\\s+")) {
            if (StringUtils.hasText(token) && token.chars().anyMatch(ch -> ch >= 0x4E00 && ch <= 0x9FA5)) {
                tokens.add(token.trim());
            }
        }
        if (tokens.isEmpty()) {
            return List.of();
        }
        List<OrderLine> lines = new ArrayList<>();
        boolean single = tokens.size() == 1;
        for (String token : tokens) {
            String product = token;
            BigDecimal qty = BigDecimal.ONE;
            boolean stated = true;
            Matcher box = Pattern.compile("^([\\u4e00-\\u9fa5A-Za-z]{1,12})(\\d+)盒$").matcher(token);
            if (box.matches()) {
                product = box.group(1);
                qty = new BigDecimal(single && rowQty != null ? rowQty : Integer.parseInt(box.group(2)));
            } else if (single && rowQty != null) {
                qty = new BigDecimal(rowQty);
            }
            OrderLine row = new OrderLine();
            row.setSeq(seq);
            row.setReceiverName(name);
            row.setReceiverMobile(phone.group(1));
            row.setRawAddress(address);
            row.setProductName(product);
            row.setOriginalProductName(product);
            row.setQuantity(qty);
            row.setQuantityStated(stated);
            if (gift) {
                row.setRemark("送");
            }
            lines.add(row);
        }
        return lines;
    }

    /** 电话前最后一段不像地名的姓名，前面必须是地址收尾字。 */
    private static String nameBeforePhone(String compact) {
        String best = "";
        int max = Math.min(6, compact.length() - 1);
        for (int len = 1; len <= max; len++) {
            String name = compact.substring(compact.length() - len);
            if (!name.matches("[\\u4e00-\\u9fa5]{1,6}") || containsPlace(name)) {
                continue;
            }
            char prev = compact.charAt(compact.length() - len - 1);
            if (PLACE.indexOf(prev) < 0) {
                continue;
            }
            best = name;
        }
        return best;
    }

    private static boolean containsPlace(String name) {
        for (int i = 0; i < name.length(); i++) {
            if (PLACE.indexOf(name.charAt(i)) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean addressLike(String text) {
        if (!StringUtils.hasText(text) || text.length() < 4) {
            return false;
        }
        return text.contains("区") || text.contains("县") || text.contains("路") || text.contains("街")
                || text.contains("号") || text.contains("小区") || text.contains("镇") || text.contains("村")
                || text.contains("园") || text.contains("楼") || text.contains("室") || text.contains("市");
    }
}
