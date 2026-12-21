package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 散客回给业务的原文只有一条规则：已经被收进字段的，不原样返回；没被收进字段的，原样返回。
 * 字段是发件人、收件人、地址、商品、会员、营业员。
 * 款已付按原文那一行返回。原文里有「新办会员」时，这个标签保持原文，不改成「积分到」。单独的「积分」也保持原文。
 * 提货、寄存、扣卡、对公支付、现金不是这些字段，也不是必填。没有就不收集，有就原样留下。
 * 门禁、送货交代这类没收进字段的句子，不进入追问，按原句回给业务。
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
    /** 冒号前是标签，后面是已经收进某个字段的值。标签用哪个词不重要。 */
    private static final Pattern LABELED_VALUE = Pattern.compile("^([^:：]{1,16})\\s*[:：]\\s*(\\S.*?)$");
    /** 「会员 王五 13700000000」这种空格分开的标签。 */
    private static final Pattern SPACED_LABEL = Pattern.compile("^([\\u4e00-\\u9fa5A-Za-z]{1,8})\\s+(\\S.*)$");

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

    /** 已经收进发件人、地址、商品、积分到、营业员、备注的行，不重复回显。款已付、积分、新办会员留原文。 */
    static boolean isStructured(String line) {
        if (!StringUtils.hasText(line) || preservesOriginalLine(line)) {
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
                || text.matches("^积分到\\s*[:：]?.+")
                || text.matches("^(?:扣款(?:会员号|会员)?|款扣肉票)\\s*[:：]?\\s*\\d{4,}.*")
                || memberValue(text) != null
                || isProductLine(text)
                || DISTRICT_ONLY.matcher(text).matches();
    }

    /** 款已付原样返回。原文有「新办会员」时整行留下。单独的「积分」也原样返回，不改成积分到。 */
    static boolean preservesOriginalLine(String line) {
        if (!StringUtils.hasText(line)) {
            return false;
        }
        String text = line.trim();
        if (text.matches("^款已付\\s*[:：]?.*") || text.contains("新办会员")) {
            return true;
        }
        return keepsMemberLabel(fieldLabel(text));
    }

    /** 「积分」，以及标签里带「新办会员」的写法，例如「新办会员/积分到」。会员积分、积分到不在这里。 */
    static boolean keepsMemberLabel(String label) {
        if (!StringUtils.hasText(label)) {
            return false;
        }
        String text = label.trim().replace(" ", "").replace("　", "");
        if ("积分".equals(text) || text.contains("新办会员")) {
            return true;
        }
        String[] parts = text.split("[/／、]");
        if (parts.length < 2) {
            return false;
        }
        for (String part : parts) {
            if (!"积分".equals(part) && !part.contains("新办会员")) {
                return false;
            }
        }
        return true;
    }

    static boolean keptOriginalPay(OrderBatch batch) {
        return keptMatches(batch, note -> note.startsWith("款已付"));
    }

    /**
     * 群收录会把识别结果收成标准正文。原文里有「新办会员」而标准正文没有时，把原文那一行放回去，
     * 并去掉因此多出来的「积分到」。
     */
    static String keepNewMemberLabel(String original, String formatted) {
        if (!StringUtils.hasText(original) || !original.contains("新办会员") || !StringUtils.hasText(formatted)) {
            return formatted;
        }
        if (formatted.contains("新办会员")) {
            return formatted;
        }
        String memberLine = "";
        for (String rawLine : original.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String line = rawLine == null ? "" : rawLine.trim();
            if (line.contains("新办会员")) {
                memberLine = line;
                break;
            }
        }
        if (!StringUtils.hasText(memberLine)) {
            return formatted;
        }
        StringBuilder out = new StringBuilder();
        boolean inserted = false;
        for (String rawLine : formatted.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            String line = rawLine == null ? "" : rawLine;
            if (line.trim().startsWith("积分到")) {
                if (!inserted) {
                    out.append(memberLine).append('\n');
                    inserted = true;
                }
                continue;
            }
            if (!StringUtils.hasText(line) && out.length() == 0) {
                continue;
            }
            out.append(line).append('\n');
        }
        if (!inserted) {
            out.append(memberLine).append('\n');
        }
        return out.toString().trim();
    }

    /** 原文里已经有「积分」或「新办会员」这一行时，不再另写一行积分到。 */
    static boolean keptOriginalMemberLabel(OrderBatch batch) {
        return keptMatches(batch, note -> {
            return keepsMemberLabel(fieldLabel(note)) || note.contains("新办会员");
        });
    }

    /**
     * 整行就是会员字段。标签里带积分、会员、扣款、款扣肉票，值是姓名、手机号或会员号。
     * 「会员积分：徐中华13382276068」和「积分到」是同一件事。带句读的交代不是会员。
     */
    static String memberValue(String line) {
        if (!StringUtils.hasText(line) || isExtra(line) || isProductLine(line) || isSentence(line)) {
            return null;
        }
        String label;
        String value;
        Matcher labeled = LABELED_VALUE.matcher(line.trim());
        Matcher spaced = SPACED_LABEL.matcher(line.trim());
        if (labeled.matches()) {
            label = labeled.group(1).trim();
            value = labeled.group(2).trim();
        } else if (spaced.matches()) {
            label = spaced.group(1).trim();
            value = spaced.group(2).trim();
        } else {
            return null;
        }
        if (!label.matches(".*(?:积分|会员|扣款|款扣肉票).*")) {
            return null;
        }
        value = value.replaceAll("[，。！？、；;!?,.]+$", "").trim();
        if (!StringUtils.hasText(value) || isSentence(value) || startsWithRequest(value)) {
            return null;
        }
        return personOrNumber(value) ? value : null;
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
     * 商品、地址和其余字段都齐了再收一次。
     * 已经收进字段的原文不再回显；没被这些字段收走的句子留下。
     */
    static void dropConsumed(OrderBatch batch) {
        dropRecognizedProducts(batch);
        dropConsumedAddresses(batch);
        dropRecognizedFields(batch);
    }

    /** 值已经写进发件人、收件人、会员、营业员的原文，不再原样回显。款已付和积分、新办会员标签留下。 */
    private static void dropRecognizedFields(OrderBatch batch) {
        if (batch == null || batch.getKeptNotes().isEmpty()) {
            return;
        }
        List<String> kept = new ArrayList<>();
        for (String note : batch.getKeptNotes()) {
            if (echoesRecognizedField(batch, note)) {
                continue;
            }
            kept.add(note);
        }
        batch.getKeptNotes().clear();
        batch.getKeptNotes().addAll(kept);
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

    /** 去掉标签后的值和已收集字段相同，这一行就是被识别过的原文。 */
    private static boolean echoesRecognizedField(OrderBatch batch, String note) {
        if (!StringUtils.hasText(note) || batch == null || isExtra(note) || isProductLine(note)
                || isSentence(note) || preservesOriginalLine(note)) {
            return false;
        }
        String text = note.trim();
        if (matchesCollected(batch, text)) {
            return true;
        }
        String value = unlabeled(text);
        return StringUtils.hasText(value) && !value.equals(text) && matchesCollected(batch, value);
    }

    private static String fieldLabel(String text) {
        Matcher labeled = LABELED_VALUE.matcher(text.trim());
        if (labeled.matches()) {
            return labeled.group(1).trim();
        }
        Matcher spaced = SPACED_LABEL.matcher(text.trim());
        if (spaced.matches()) {
            return spaced.group(1).trim();
        }
        return "";
    }

    private static boolean keptMatches(OrderBatch batch, java.util.function.Predicate<String> test) {
        if (batch == null) {
            return false;
        }
        for (String note : batch.getKeptNotes()) {
            if (StringUtils.hasText(note) && test.test(note.trim())) {
                return true;
            }
        }
        return false;
    }

    private static String unlabeled(String text) {
        Matcher labeled = LABELED_VALUE.matcher(text);
        if (labeled.matches()) {
            return labeled.group(2).trim().replaceAll("[，。！？、；;!?,.]+$", "").trim();
        }
        Matcher spaced = SPACED_LABEL.matcher(text);
        if (spaced.matches() && spaced.group(1).matches(".*(?:积分|会员|营业|销售|发件|收件|寄件|发货|款).*")) {
            return spaced.group(2).trim().replaceAll("[，。！？、；;!?,.]+$", "").trim();
        }
        return "";
    }

    private static boolean matchesCollected(OrderBatch batch, String value) {
        if (samePerson(value, batch.getMemberName(), batch.getMemberMobile())) {
            return true;
        }
        if (sameText(value, batch.getSalesperson()) || sameText(value, batch.getPayTime())) {
            return true;
        }
        if (batch.getLines() == null) {
            return false;
        }
        for (OrderLine line : batch.getLines()) {
            if (line == null) {
                continue;
            }
            if (samePerson(value, line.getSenderName(), line.getSenderMobile())
                    || samePerson(value, line.getReceiverName(), line.getReceiverMobile())) {
                return true;
            }
        }
        return false;
    }

    private static boolean samePerson(String value, String name, String mobile) {
        if (!StringUtils.hasText(value) || (!StringUtils.hasText(name) && !StringUtils.hasText(mobile))) {
            return false;
        }
        String[] got = OrderAddressEngine.splitNameMobile(value);
        String gotName = compact(got[0]);
        String gotMobile = compact(got[1]);
        String wantName = compact(name);
        String wantMobile = compact(mobile);
        if (StringUtils.hasText(wantMobile) && wantName.contains(wantMobile)) {
            wantName = wantName.replace(wantMobile, "");
        }
        if (StringUtils.hasText(wantMobile) && wantMobile.equals(gotMobile)) {
            if (StringUtils.hasText(wantName) && StringUtils.hasText(gotName)) {
                return gotName.equals(wantName);
            }
            return !StringUtils.hasText(gotName);
        }
        return StringUtils.hasText(wantName) && !StringUtils.hasText(wantMobile)
                && gotName.equals(wantName) && !StringUtils.hasText(gotMobile);
    }

    private static boolean sameText(String value, String field) {
        String wanted = compact(field);
        return wanted.length() >= 1 && compact(value).equals(wanted);
    }

    private static boolean personOrNumber(String value) {
        String[] got = OrderAddressEngine.splitNameMobile(value);
        if (StringUtils.hasText(got[1])) {
            String name = compact(got[0]);
            return name.isEmpty() || name.matches("[\\u4e00-\\u9fa5·]{1,8}");
        }
        return compact(value).matches("\\d{4,}");
    }

    /** 句中的逗号、句号才算交代。行末多打的一个句号仍可以是字段。 */
    private static boolean isSentence(String text) {
        String body = text.replaceAll("[，。！？、；;!?,.]+$", "");
        return body.matches(".*[，。！？、；;!?].*");
    }

    private static boolean startsWithRequest(String text) {
        return text.startsWith("请") || text.startsWith("别") || text.startsWith("不要");
    }

    private static String compact(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        return text.trim().replaceAll("[\\s:：]+", "");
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
