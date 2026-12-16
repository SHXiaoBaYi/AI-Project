package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 大客户常发的无表头清单：一行里是地址、收货人、电话和只数，多行是多个收货人。
 */
final class OrderLooseListParser {

    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1\\d{10})(?!\\d)");
    private static final Pattern NAME_PHONE = Pattern.compile("([\\u4e00-\\u9fa5]{2,4})\\s*(?:电话)?\\s*(1\\d{10})");
    private static final Pattern QTY = Pattern.compile("([0-9一二两三四五六七八九十]+)\\s*[只件]");

    private OrderLooseListParser() {
    }

    static OrderBatch parse(String text) {
        OrderBatch batch = new OrderBatch();
        if (!StringUtils.hasText(text) || text.contains("收件人") || text.contains("收货人")) {
            return batch;
        }
        StringBuilder buf = new StringBuilder();
        for (String raw : text.replace("\r\n", "\n").split("\n")) {
            String line = raw == null ? "" : raw.trim();
            if (!StringUtils.hasText(line) || line.startsWith("文件名")) {
                continue;
            }
            if (!buf.isEmpty()) {
                buf.append(' ');
            }
            buf.append(line);
            if (PHONE.matcher(buf).find()) {
                OrderLine parsed = emit(buf.toString());
                if (parsed != null) {
                    parsed.setSeq(batch.getLines().size() + 1);
                    batch.getLines().add(parsed);
                }
                buf.setLength(0);
            }
        }
        return batch;
    }

    private static OrderLine emit(String text) {
        Matcher phone = NAME_PHONE.matcher(text);
        if (!phone.find()) {
            Matcher only = PHONE.matcher(text);
            if (!only.find()) {
                return null;
            }
            OrderLine line = new OrderLine();
            line.setReceiverMobile(only.group(1));
            line.setRawAddress(cleanupAddress(text.replace(only.group(1), "")));
            applyQty(line, text);
            return addressLike(line.getRawAddress()) ? line : null;
        }
        OrderLine line = new OrderLine();
        line.setReceiverName(phone.group(1));
        line.setReceiverMobile(phone.group(2));
        String address = text.substring(0, phone.start());
        String tail = text.substring(phone.end());
        line.setRawAddress(cleanupAddress(address));
        applyQty(line, tail + text);
        return addressLike(line.getRawAddress()) ? line : null;
    }

    private static void applyQty(OrderLine line, String text) {
        Matcher qty = QTY.matcher(text);
        if (!qty.find()) {
            return;
        }
        BigDecimal n = chineseQty(qty.group(1));
        if (n == null) {
            return;
        }
        line.setQuantity(n);
        line.setQuantityStated(true);
    }

    private static BigDecimal chineseQty(String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        return switch (token.trim()) {
            case "一" -> BigDecimal.ONE;
            case "二", "两" -> new BigDecimal("2");
            case "三" -> new BigDecimal("3");
            case "四" -> new BigDecimal("4");
            case "五" -> new BigDecimal("5");
            case "六" -> new BigDecimal("6");
            case "七" -> new BigDecimal("7");
            case "八" -> new BigDecimal("8");
            case "九" -> new BigDecimal("9");
            case "十" -> BigDecimal.TEN;
            default -> {
                try {
                    yield new BigDecimal(token.trim());
                } catch (Exception ex) {
                    yield null;
                }
            }
        };
    }

    private static boolean addressLike(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        return text.contains("区") || text.contains("县") || text.contains("路") || text.contains("街")
                || text.contains("号") || text.contains("小区") || text.contains("镇") || text.contains("村")
                || text.contains("园") || text.contains("楼") || text.contains("室");
    }

    private static String cleanupAddress(String text) {
        if (text == null) {
            return "";
        }
        String value = text.replace("电话", "")
                .replaceAll("^[0-9]+[、.．]\\s*", "")
                .replaceAll("[，,。；;]+$", "")
                .replaceAll("\\s+", "")
                .trim();
        return value;
    }
}
