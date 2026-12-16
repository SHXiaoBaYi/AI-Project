package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 大客户名单截图：一行一个收货人，列序是姓名、电话、地址、商品、数量。
 * 没有「收件人 / 发件人」字样，不能当成散客正文。
 */
final class OrderRosterParser {

    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1\\d{10})(?!\\d)");
    private static final Pattern SPACED = Pattern.compile(
            "^([\\u4e00-\\u9fa5A-Za-z]{1,8})\\s+(1\\d{10})\\s+(.+?)\\s+(\\S+?)\\s+(\\d+(?:\\.\\d+)?)\\s*$");

    private OrderRosterParser() {
    }

    static OrderBatch parse(String text) {
        OrderBatch batch = new OrderBatch();
        if (!StringUtils.hasText(text) || text.contains("收件人") || text.contains("收货人")
                || text.contains("发件人") || text.contains("发货人")) {
            return batch;
        }
        int seq = 0;
        for (String raw : text.replace("\r\n", "\n").split("\n")) {
            String line = raw == null ? "" : raw.trim();
            if (!StringUtils.hasText(line) || line.startsWith("文件名")) {
                continue;
            }
            OrderLine row = emit(line);
            if (row == null) {
                continue;
            }
            row.setSeq(++seq);
            batch.getLines().add(row);
        }
        return batch;
    }

    private static OrderLine emit(String line) {
        String[] cells = line.split("\\t");
        if (cells.length >= 5 && cells[1].trim().matches("1\\d{10}")) {
            return row(cells[0], cells[1], cells[2], cells[3], cells[4]);
        }
        Matcher spaced = SPACED.matcher(line.replace('\t', ' '));
        if (!spaced.matches()) {
            return null;
        }
        return row(spaced.group(1), spaced.group(2), spaced.group(3), spaced.group(4), spaced.group(5));
    }

    private static OrderLine row(String name, String phone, String address, String product, String qtyText) {
        String receiver = name == null ? "" : name.trim();
        String mobile = phone == null ? "" : phone.trim();
        String place = address == null ? "" : address.trim();
        String goods = product == null ? "" : product.trim();
        if (!receiver.matches("[\\u4e00-\\u9fa5A-Za-z]{1,8}") || !mobile.matches("1\\d{10}")) {
            return null;
        }
        if (!addressLike(place) || !StringUtils.hasText(goods) || PHONE.matcher(goods).find()) {
            return null;
        }
        BigDecimal qty;
        try {
            qty = new BigDecimal(qtyText.trim());
        } catch (Exception ex) {
            return null;
        }
        if (qty.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        OrderLine line = new OrderLine();
        line.setReceiverName(receiver);
        line.setReceiverMobile(mobile);
        line.setRawAddress(place);
        line.setProductName(goods);
        line.setOriginalProductName(goods);
        line.setQuantity(qty);
        line.setQuantityStated(true);
        return line;
    }

    private static boolean addressLike(String text) {
        if (!StringUtils.hasText(text) || text.length() < 4) {
            return false;
        }
        return text.contains("区") || text.contains("县") || text.contains("路") || text.contains("街")
                || text.contains("号") || text.contains("栋") || text.contains("幢") || text.contains("室")
                || text.contains("市") || text.contains("镇") || text.contains("园");
    }
}
