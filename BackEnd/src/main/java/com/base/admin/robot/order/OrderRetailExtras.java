package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 散客补全地址、品名时，收集字段以外的原文要原样留下。
 * 提货、寄存、扣卡、对公支付、现金不是商品，也不是必填。没有就不收集。
 * 积分仍走会员字段，补全后写成「积分到」。
 * 客户另外写来的句子，例如门禁、送货交代，不进入追问，按原句回给业务。
 */
final class OrderRetailExtras {

    private static final Pattern LABELED = Pattern.compile(
            "^(?:寄存|扣卡|对公支付|对公转账|对公|现金支付|现金)\\s*[:：]\\s*\\S.*$");
    private static final Pattern PRODUCT_HEADER = Pattern.compile("^产品\\s*[:：]?\\s*$");
    /** 与订单解析一致：「冰碴全羊1件」「冰碴全羊 1件」「产品：冰碴全羊1件」都是商品行。 */
    private static final Pattern PRODUCT_QTY = Pattern.compile(
            "^(?:(?:产品|商品|品名|商品名称)\\s*[:：]\\s*)?.+?\\s*\\d+(?:\\.\\d+)?\\s*件\\s*$");
    /** 业务补区县时单独回的「西湖区」，已经写进地址，不再原样重复。 */
    private static final Pattern DISTRICT_ONLY = Pattern.compile("^[\\u4e00-\\u9fa5]{1,8}(?:区|县)$");

    private OrderRetailExtras() {
    }

    static boolean isExtra(String line) {
        if (!StringUtils.hasText(line)) {
            return false;
        }
        String text = line.trim();
        return OrderTextParser.isPickupStock(text) || LABELED.matcher(text).matches();
    }

    /** 产品下面、没有句读的短名称仍当商品。带逗号或交代口吻的句子不当商品。 */
    static boolean looksLikeLooseProduct(String line) {
        if (!StringUtils.hasText(line)) {
            return false;
        }
        String text = line.trim();
        if (text.length() > 30 || text.contains("：") || text.contains(":")) {
            return false;
        }
        if (text.matches(".*[，。！？、；;!?].*")) {
            return false;
        }
        return !text.startsWith("请") && !text.startsWith("别") && !text.startsWith("不要");
    }

    /** 已经收进发件人、地址、商品、款已付、积分、营业员、备注的行，不重复回显。 */
    static boolean isStructured(String line) {
        if (!StringUtils.hasText(line)) {
            return false;
        }
        String text = line.trim();
        return text.matches("^(?:发件人|发货人|寄件人)\\s*[:：].+")
                || text.matches("^收(?:件|货)人\\s*\\d*\\s*[:：].+")
                || text.matches("^地址\\s*[:：].+")
                || PRODUCT_HEADER.matcher(text).matches()
                || text.matches("^(?:营业员|销售员)\\s*[:：]?.+")
                || text.matches("^销售\\s*[:：].+")
                || text.matches("^备注\\s*[:：].+")
                || text.matches("^款已付\\s*[:：]?.+")
                || text.matches("^积分到\\s*[:：]?.+")
                || text.matches("^积分\\s*[:：].+")
                || text.matches("^新办会员\\s*[:：]?.+")
                || text.matches("^(?:扣款(?:会员号|会员)?|款扣肉票)\\s*[:：]?\\s*\\d{4,}.*")
                || PRODUCT_QTY.matcher(text).matches()
                || DISTRICT_ONLY.matcher(text).matches();
    }

    static void keepFrom(OrderBatch batch, String raw) {
        if (batch == null || !StringUtils.hasText(raw)) {
            return;
        }
        List<String> found = new ArrayList<>();
        boolean inProducts = false;
        for (String rawLine : raw.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String line = rawLine == null ? "" : rawLine.trim();
            if (!StringUtils.hasText(line)) {
                continue;
            }
            if (PRODUCT_HEADER.matcher(line).matches()) {
                inProducts = true;
                continue;
            }
            if (isExtra(line)) {
                push(found, line);
                inProducts = false;
                continue;
            }
            if (isStructured(line)) {
                if (!PRODUCT_QTY.matcher(line).matches()) {
                    inProducts = false;
                }
                continue;
            }
            if (inProducts && looksLikeLooseProduct(line)) {
                continue;
            }
            push(found, line);
        }
        batch.getKeptNotes().clear();
        batch.getKeptNotes().addAll(found);
        dropRecognizedProducts(batch);
    }

    /** 已经识别成商品的原文，包括后来被换成标准名的那一行，不再当其他内容回显。 */
    static void dropRecognizedProducts(OrderBatch batch) {
        if (batch == null || batch.getLines() == null || batch.getKeptNotes().isEmpty()) {
            return;
        }
        List<String> kept = new ArrayList<>();
        for (String note : batch.getKeptNotes()) {
            if (!echoesProduct(batch, note)) {
                kept.add(note);
            }
        }
        batch.getKeptNotes().clear();
        batch.getKeptNotes().addAll(kept);
    }

    private static boolean echoesProduct(OrderBatch batch, String note) {
        String body = note.trim().replaceFirst("^(?:产品|商品|品名|商品名称)\\s*[:：]\\s*", "");
        String compact = body.replaceAll("\\s+", "");
        if (!StringUtils.hasText(compact)) {
            return false;
        }
        for (OrderLine line : batch.getLines()) {
            if (line == null) {
                continue;
            }
            if (sameProductText(compact, line.getOriginalProductName())
                    || sameProductText(compact, line.getProductName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameProductText(String compactNote, String productName) {
        if (!StringUtils.hasText(productName)) {
            return false;
        }
        String name = productName.trim().replaceAll("\\s+", "");
        if (!StringUtils.hasText(name)) {
            return false;
        }
        return compactNote.equals(name) || compactNote.matches(Pattern.quote(name) + "\\d+(?:\\.\\d+)?件");
    }

    private static void push(List<String> found, String line) {
        if (!found.contains(line)) {
            found.add(line);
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
