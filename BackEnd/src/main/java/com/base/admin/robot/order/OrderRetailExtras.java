package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.util.regex.Pattern;

/**
 * 散客原文里可能带着提货、寄存、扣卡、对公支付、现金。
 * 这些不是商品，也不是必填项；补地址、补品名时按原句留下。没有就不收集。
 * 积分仍走会员字段，补全后写成「积分到」。
 */
final class OrderRetailExtras {

    private static final Pattern LABELED = Pattern.compile(
            "^(?:寄存|扣卡|对公支付|对公转账|对公|现金支付|现金)\\s*[:：]\\s*\\S.*$");

    private OrderRetailExtras() {
    }

    static boolean isExtra(String line) {
        if (!StringUtils.hasText(line)) {
            return false;
        }
        String text = line.trim();
        return OrderTextParser.isPickupStock(text) || LABELED.matcher(text).matches();
    }

    static void keepFrom(OrderBatch batch, String raw) {
        if (batch == null || !StringUtils.hasText(raw)) {
            return;
        }
        for (String rawLine : raw.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String line = rawLine == null ? "" : rawLine.trim();
            if (isExtra(line)) {
                add(batch, line);
            }
        }
    }

    static void add(OrderBatch batch, String line) {
        if (batch == null || !StringUtils.hasText(line)) {
            return;
        }
        String text = line.trim();
        if (!batch.getKeptNotes().contains(text)) {
            batch.getKeptNotes().add(text);
        }
    }

    static void copy(OrderBatch from, OrderBatch to) {
        if (from == null || to == null) {
            return;
        }
        for (String note : from.getKeptNotes()) {
            add(to, note);
        }
    }
}
