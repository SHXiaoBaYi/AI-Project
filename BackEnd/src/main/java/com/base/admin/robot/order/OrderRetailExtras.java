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
    /**
     * 商品行：有无空格、有没有「产品：」、句末标点、乘号数量，都算已经收进商品。
     * 「冰碴全羊1件」「冰碴全羊 1件。」「产品：冰碴全羊×1」都不再当其他内容回显。
     */
    private static final Pattern PRODUCT_QTY = Pattern.compile(
            "^(?:(?:产品|商品|品名|商品名称)\\s*[:：]\\s*)?.+?"
                    + "(?:\\s*[*xX×]\\s*\\d+(?:\\.\\d+)?|\\s*\\d+(?:\\.\\d+)?\\s*件)"
                    + "\\s*[，。！？、；;!?,.]*$");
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

    static boolean isProductLine(String line) {
        if (!StringUtils.hasText(line) || isExtra(line)) {
            return false;
        }
        return PRODUCT_QTY.matcher(line.trim()).matches();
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

    /** 「冰碴全羊。」这种只多了句号的品名，仍是商品，不当其他内容。 */
    static boolean looksLikeProductFragment(String line) {
        if (!StringUtils.hasText(line)) {
            return false;
        }
        String text = line.trim().replaceAll("[，。！？、；;!?,.]+$", "").trim();
        return looksLikeLooseProduct(text);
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
                || isProductLine(text)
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
            if (inProducts && (looksLikeLooseProduct(line) || looksLikeProductFragment(line))) {
                continue;
            }
            push(found, line);
        }
        batch.getKeptNotes().clear();
        batch.getKeptNotes().addAll(found);
        dropConsumed(batch);
    }

    /**
     * 商品、地址补全结束后再收一次。
     * 已经收进商品或写进补全地址的原文不再回显；门禁、送货交代这类句子留下。
     */
    static void dropConsumed(OrderBatch batch) {
        dropRecognizedProducts(batch);
        dropConsumedAddresses(batch);
    }

    /** 已经识别成商品的原文，包括后来被换成标准名的那一行，不再当其他内容回显。 */
    static void dropRecognizedProducts(OrderBatch batch) {
        if (batch == null || batch.getLines() == null || batch.getKeptNotes().isEmpty()) {
            return;
        }
        List<String> kept = new ArrayList<>();
        for (String note : batch.getKeptNotes()) {
            if (isProductLine(note) || echoesProduct(batch, note)) {
                continue;
            }
            kept.add(note);
        }
        batch.getKeptNotes().clear();
        batch.getKeptNotes().addAll(kept);
    }

    private static void dropConsumedAddresses(OrderBatch batch) {
        if (batch == null || batch.getLines() == null || batch.getKeptNotes().isEmpty()) {
            return;
        }
        List<String> kept = new ArrayList<>();
        for (String note : batch.getKeptNotes()) {
            if (!echoesAddress(batch, note)) {
                kept.add(note);
            }
        }
        batch.getKeptNotes().clear();
        batch.getKeptNotes().addAll(kept);
    }

    /** 整行就是已经写进地址的那一截时不再回显。带句读的交代留下。 */
    private static boolean echoesAddress(OrderBatch batch, String note) {
        if (!StringUtils.hasText(note) || isExtra(note) || isProductLine(note)) {
            return false;
        }
        String body = note.trim().replaceFirst("^地址\\s*[:：]\\s*", "");
        if (body.matches(".*[，。！？、；;!?].*")
                || body.startsWith("请") || body.startsWith("别") || body.startsWith("不要")) {
            return false;
        }
        String compact = compactAddress(body);
        if (compact.length() < 6) {
            return false;
        }
        for (OrderLine line : batch.getLines()) {
            if (line == null) {
                continue;
            }
            String raw = compactAddress(line.getRawAddress());
            String full = compactAddress(line.getFullAddress());
            if (containsAddress(raw, compact) || containsAddress(full, compact)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAddress(String address, String fragment) {
        return StringUtils.hasText(address) && address.length() >= fragment.length() && address.contains(fragment);
    }

    private static String compactAddress(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        return text.trim().replaceAll("[\\s\\-—–－]+", "");
    }

    private static boolean echoesProduct(OrderBatch batch, String note) {
        String compact = productBody(note);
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

    /** 去掉标签、空格、句末标点和件数，剩下的才拿来对品名。 */
    private static String productBody(String note) {
        String body = note.trim().replaceFirst("^(?:产品|商品|品名|商品名称)\\s*[:：]\\s*", "");
        body = body.replaceAll("[，。！？、；;!?,.]+$", "");
        body = body.replaceAll("\\s+", "");
        body = body.replaceAll("(?:[*xX×]\\d+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?件|（\\d+(?:\\.\\d+)?件）|\\(\\d+(?:\\.\\d+)?件\\))$", "");
        return body;
    }

    private static boolean sameProductText(String compactNote, String productName) {
        if (!StringUtils.hasText(productName)) {
            return false;
        }
        String name = productBody(productName);
        if (!StringUtils.hasText(name)) {
            return false;
        }
        return compactNote.equals(name);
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
