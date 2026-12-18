package com.base.admin.robot.order;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Getter;
import lombok.Setter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 发货单单聊：先识别内容，缺必要字段就留下草稿追问；齐了再出标准发货单。
 * 自动补全和追问收集的说明只放进截图的信息备注，不写入发货单文件。
 */
@Service
public class OrderShipDraftService {

    private static final Pattern QTY_LINE = Pattern.compile("^(.+?)\\s*(\\d+(?:\\.\\d+)?)\\s*件\\s*$");
    /** 追问示例常把「冰碴驹俐全羊 1件」夹在积分到和营业员中间，不能算进上一个标签的内容。 */
    private static final Pattern EMBEDDED_PRODUCT = Pattern.compile(
            "([\\u4e00-\\u9fa5][\\u4e00-\\u9fa5A-Za-z0-9（）()·\\-]{0,40}?)\\s*(\\d+(?:\\.\\d+)?)\\s*件");
    private static final Pattern QTY_ONLY = Pattern.compile("^(\\d+(?:\\.\\d+)?)\\s*件?\\s*$");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1\\d{10}|400\\d{7})(?!\\d)");
    private static final Pattern LABEL = Pattern.compile(
            "^(发货人电话|发件人电话|寄件人电话|发货人|发件人|寄件人|收货人电话|收件人电话|收货人|收件人|收货地址|邮寄地址|地址|积分到|会员|营业员|销售员|销售|商品数量|数量|商品名称|商品|产品|品名)\\s*[:：]?\\s*(.*)$");
    /** 同一句里可以连着写「发货人 … 积分到 … 营业员 …」，后面的标签不能算进发货人姓名。 */
    private static final Pattern INLINE_LABEL = Pattern.compile(
            "(发货人电话|发件人电话|寄件人电话|发货人|发件人|寄件人|收货人电话|收件人电话|收货人|收件人|收货地址|邮寄地址|地址|积分到|会员|营业员|销售员|销售|商品数量|数量|商品名称|商品|产品|品名)\\s*[:：]?");

    private final OrderTextAiAssist textAiAssist;
    private final OrderTextParser textParser;
    private final OrderAddressEngine addressEngine;
    private final OrderExcelWriter excelWriter;
    private final OrderShipCompletedImageRenderer imageRenderer;
    private final OrderFileContentParser fileParser;
    private final OrderGoodsCodeService goodsCodeService;

    public OrderShipDraftService(OrderTextAiAssist textAiAssist,
                                 OrderTextParser textParser,
                                 OrderAddressEngine addressEngine,
                                 OrderExcelWriter excelWriter,
                                 OrderShipCompletedImageRenderer imageRenderer,
                                 OrderFileContentParser fileParser,
                                 @Autowired(required = false) OrderGoodsCodeService goodsCodeService) {
        this.textAiAssist = textAiAssist;
        this.textParser = textParser;
        this.addressEngine = addressEngine;
        this.excelWriter = excelWriter;
        this.imageRenderer = imageRenderer;
        this.fileParser = fileParser;
        this.goodsCodeService = goodsCodeService;
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Draft {
        private OrderBatch batch = new OrderBatch();
        private List<String> manualNotes = new ArrayList<>();
        /** 已经看过的原文，方便下一句和前面的图片、表格、文档合在一起再识别。 */
        private String corpus = "";
        /** 第一句就是带收件人、地址、货品的散客正文。齐了只回可复制文字，不出确认图和发货单文件。 */
        private boolean labeledOrder;
        /** 这张单来自表格或文档。齐了才出发货单文件，不能被后面的补句改成散客。 */
        private boolean spreadsheetBacked;
        /** DeepSeek 判定：retail 散客，wholesale 大客户。空表示没走模型，按原文规则判断。 */
        private String customerKind = "";
    }

    public record Result(Draft draft, List<String> missing, byte[] excel, byte[] png, String copyText) {
        public boolean ready() {
            return missing != null && missing.isEmpty() && excel != null && excel.length > 0;
        }
    }

    public Result accept(Draft current, String raw, byte[] spreadsheet, boolean followUp) throws Exception {
        Draft draft = current == null ? new Draft() : current;
        if (draft.getBatch() == null) {
            draft.setBatch(new OrderBatch());
        }
        if (draft.getManualNotes() == null) {
            draft.setManualNotes(new ArrayList<>());
        }
        String text = raw == null ? "" : raw.trim();
        boolean hasInput = StringUtils.hasText(text) || (spreadsheet != null && spreadsheet.length > 0);
        if (StringUtils.hasText(text)) {
            draft.setCorpus(appendCorpus(draft.getCorpus(), text));
        }
        OrderBatch before = copyBatch(draft.getBatch());
        OrderBatch next;
        if (!hasInput) {
            next = draft.getBatch();
        } else {
            boolean replay = followUp && (draft.getBatch().getLines() == null || draft.getBatch().getLines().isEmpty())
                    && StringUtils.hasText(draft.getCorpus());
            String source = replay ? draft.getCorpus() : text;
            boolean singleText = spreadsheet == null || spreadsheet.length == 0;
            boolean aiFirst = singleText && StringUtils.hasText(source)
                    && (!followUp || replay || textParser.looksLikeOrderText(source));
            OrderBatch incoming = recognize(source, spreadsheet, aiFirst);
            boolean replace = followUp && textParser.looksLikeOrderText(text) && !incoming.getLines().isEmpty();
            if (!followUp || replace) {
                next = incoming;
            } else {
                next = copyBatch(draft.getBatch());
                mergeFill(next, incoming);
                applyLoose(next, text);
                supplementReceiverAddress(next, text);
                applyDistrictReply(next, text);
            }
            if (followUp) {
                addNotes(draft.getManualNotes(), diffNotes(before, next));
            }
        }
        if (spreadsheet != null && spreadsheet.length > 0) {
            draft.setSpreadsheetBacked(true);
        }
        String corpus = draft.getCorpus() == null ? "" : draft.getCorpus();
        if (StringUtils.hasText(next.getCustomerKind())) {
            draft.setCustomerKind(next.getCustomerKind());
        }
        applyCustomerKind(draft, next, text, corpus);
        if ((spreadsheet == null || spreadsheet.length == 0) && !draft.isSpreadsheetBacked()
                && ("retail".equals(draft.getCustomerKind()) || draft.isLabeledOrder()
                || "retail".equals(next.getCustomerKind()))) {
            OrderRetailExtras.keepFrom(next, corpus);
        }
        shareBigCustomer(next, draft.getCorpus());
        finish(next, draft.getManualNotes(), draft.getCorpus());
        draft.setBatch(next);
        List<String> missing = missingFor(draft, next, spreadsheet);
        if (missing.isEmpty()) {
            finish(next, draft.getManualNotes(), draft.getCorpus());
            missing = missingFor(draft, next, spreadsheet);
        }
        if (!missing.isEmpty()) {
            return new Result(draft, missing, null, null, OrderImportService.formatCopyText(next));
        }
        byte[] excel = excelWriter.writeShipSheet(next);
        byte[] png = imageRenderer.render(next);
        return new Result(draft, List.of(), excel, png, OrderImportService.formatCopyText(next));
    }

    /**
     * 散客一开始没识别出积分、会员时，不让业务再补会员或营业员。
     * 地址和产品按原文补齐后就可以直接回。大客户仍一次只问当前最缺的一项。
     * 发货人和发货人电话算同一问。业务一次回复里写了多项，仍然全部收下。
     */
    private List<String> missingFor(Draft draft, OrderBatch batch, byte[] spreadsheet) {
        List<String> missing = new ArrayList<>(missingOf(batch));
        if (retailWithoutMember(draft, batch, spreadsheet)) {
            missing.removeIf(item -> item.contains("会员") || item.contains("积分")
                    || item.contains("营业员") || item.contains("销售"));
        }
        return missing;
    }

    /** 散客，且会员姓名、积分手机都还是空的。表格和大客户不走这条。 */
    private static boolean retailWithoutMember(Draft draft, OrderBatch batch, byte[] spreadsheet) {
        if (draft == null || draft.isSpreadsheetBacked() || "wholesale".equals(draft.getCustomerKind())) {
            return false;
        }
        if (spreadsheet != null && spreadsheet.length > 0) {
            return false;
        }
        if (!draft.isLabeledOrder() && !"retail".equals(draft.getCustomerKind())) {
            return false;
        }
        return batch == null
                || (!StringUtils.hasText(batch.getMemberName()) && !phoneOk(batch.getMemberMobile()));
    }

    public boolean readyRetailOrder(Draft draft, String text, byte[] spreadsheet, boolean followUp) {
        if (spreadsheet != null && spreadsheet.length > 0) {
            return false;
        }
        if (draft != null && draft.isSpreadsheetBacked()) {
            return false;
        }
        if (draft != null && "wholesale".equals(draft.getCustomerKind())) {
            return false;
        }
        if (draft != null && "retail".equals(draft.getCustomerKind())) {
            return true;
        }
        if (draft != null && draft.isLabeledOrder()) {
            return true;
        }
        String corpus = draft == null || draft.getCorpus() == null ? "" : draft.getCorpus();
        if (textParser.looksLikeOrderText(corpus) || textParser.looksLikeOrderText(text)) {
            return true;
        }
        return readyRetailOrder(text, spreadsheet, followUp);
    }

    public static String askText(List<String> missing) {
        List<String> one = firstQuestion(missing);
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        for (String item : one) {
            labels.add(askLabel(item));
        }
        if (labels.isEmpty()) {
            return "";
        }
        return "该笔订单缺少 " + String.join("，", labels) + "？\n例如：" + exampleOf(one)
                + "\n回复「终止收集」则这张单作废。";
    }

    static List<String> firstQuestion(List<String> missing) {
        List<String> pending = new ArrayList<>();
        if (missing != null) {
            for (String item : missing) {
                if (StringUtils.hasText(item)) {
                    pending.add(item.trim());
                }
            }
        }
        if (pending.isEmpty()) {
            return List.of();
        }
        List<String> one = new ArrayList<>();
        one.add(pending.get(0));
        if ("发货人".equals(pending.get(0)) && pending.size() > 1 && "发货人电话".equals(pending.get(1))) {
            one.add(pending.get(1));
        }
        return one;
    }

    private static String askLabel(String item) {
        if (item.contains("会员") || item.contains("积分到")) {
            return "会员积分到哪里";
        }
        if (item.contains("营业员") || item.contains("销售")) {
            return "营业员";
        }
        if (item.contains("具体是哪种商品") || item.contains("请发具体商品名称")) {
            return item;
        }
        if (item.endsWith("的数量")) {
            return item;
        }
        if (item.endsWith("的姓名")) {
            return "收货人";
        }
        if (item.endsWith("的电话")) {
            return "收货人电话";
        }
        if (item.contains("还没补到区")) {
            return "收货地址的区/县";
        }
        if (item.endsWith("的地址")) {
            return "收货人地址";
        }
        return item;
    }

    private static String exampleOf(List<String> missing) {
        List<String> parts = new ArrayList<>();
        boolean sender = missing.stream().anyMatch(item -> "发货人".equals(item) || "发货人电话".equals(item));
        if (sender) {
            parts.add("发货人 张三 13800138000");
        }
        boolean member = missing.stream().anyMatch(item -> item.contains("会员") || item.contains("积分"));
        if (member) {
            parts.add("积分到 张三 13800138000");
        }
        boolean receiver = missing.stream().anyMatch(item -> item.contains("收货人") || item.endsWith("的姓名")
                || (item.endsWith("的电话") && !item.contains("发货人")));
        if (receiver) {
            parts.add("收货人 李四 13900000000");
        }
        if (missing.stream().anyMatch(item -> item.contains("还没补到区"))) {
            parts.add("西湖区");
        } else if (missing.stream().anyMatch(item -> item.contains("地址"))) {
            parts.add("地址 浙江省杭州市西湖区文三路100号");
        }
        if (missing.stream().anyMatch(item -> item.contains("具体是哪种商品") || item.contains("请发具体商品名称"))) {
            parts.add("冰碴驹俐全羊 1件");
        } else if (missing.stream().anyMatch(item -> item.contains("商品") || item.contains("数量"))) {
            parts.add("全羊 1件");
        }
        if (missing.stream().anyMatch(item -> item.contains("营业员") || item.contains("销售"))) {
            parts.add("营业员 小雪");
        }
        return String.join(" ", parts);
    }

    /** 没有进行中的草稿时，只有新的订单正文、清单或表格才开单。补发货人、积分到这类句子不再另开一张缺项单。 */
    public boolean opensNewDraft(String text, byte[] spreadsheet) {
        if (spreadsheet != null && spreadsheet.length > 0) {
            return true;
        }
        if (!StringUtils.hasText(text)) {
            return false;
        }
        if (textParser.looksLikeOrderText(text)) {
            return true;
        }
        return !OrderLooseListParser.parse(text).getLines().isEmpty();
    }

    /** 第一句就是标准散客订单、不用再追问时，把补齐后的正文直接回给业务复制。 */
    public boolean readyRetailOrder(String text, byte[] spreadsheet, boolean followUp) {
        return !followUp
                && (spreadsheet == null || spreadsheet.length == 0)
                && textParser.looksLikeOrderText(text);
    }

    public static String retailReply(String copyText) {
        String body = copyText == null ? "" : copyText.trim();
        if (!StringUtils.hasText(body)) {
            return "产品和地址已齐，可直接复制以上内容到下单群。并@小灵通";
        }
        return body + "\n\n产品和地址已齐，可直接复制以上内容到下单群。并@小灵通";
    }

    /** DeepSeek 说了散客或大客户就按它走。没说时，带收件人标签且不是多人名单的仍算散客。 */
    private void applyCustomerKind(Draft draft, OrderBatch next, String text, String corpus) {
        if (draft.isSpreadsheetBacked()) {
            return;
        }
        String kind = draft.getCustomerKind() == null ? "" : draft.getCustomerKind();
        if ("wholesale".equals(kind) || manyReceivers(next)) {
            draft.setLabeledOrder(false);
            return;
        }
        if ("retail".equals(kind)) {
            draft.setLabeledOrder(true);
            return;
        }
        if (!draft.isLabeledOrder()
                && (textParser.looksLikeOrderText(text) || textParser.looksLikeOrderText(corpus))) {
            draft.setLabeledOrder(true);
        }
    }

    /** 同一张名单里已经有多名收货人，是大客户批量，不是散客。 */
    private static boolean manyReceivers(OrderBatch batch) {
        if (batch == null || batch.getLines() == null) {
            return false;
        }
        java.util.Set<String> mobiles = new java.util.LinkedHashSet<>();
        for (OrderLine line : batch.getLines()) {
            if (line != null && StringUtils.hasText(line.getReceiverMobile())) {
                mobiles.add(line.getReceiverMobile().trim());
            }
        }
        return mobiles.size() >= 3;
    }

    OrderBatch recognize(String raw, byte[] spreadsheet) {
        return recognize(raw, spreadsheet, false);
    }

    /**
     * 发货单文字先问 DeepSeek。模型给出字段和散客/大客户后，再交给后面的地址、品名补全。
     * 模型没有结果时，再按名单、标签正文、清单规则识别。
     */
    OrderBatch recognize(String raw, byte[] spreadsheet, boolean aiFirst) {
        if (aiFirst && (spreadsheet == null || spreadsheet.length == 0)
                && StringUtils.hasText(raw) && textAiAssist != null) {
            Optional<OrderBatch> ai = textAiAssist.parse(raw);
            if (ai.isPresent() && !ai.get().getLines().isEmpty()) {
                OrderBatch parsed = ai.get();
                if (!mentionsMember(raw)) {
                    parsed.setMemberName("");
                    parsed.setMemberMobile("");
                }
                return parsed;
            }
        }
        if (spreadsheet == null || spreadsheet.length == 0) {
            OrderBatch roster = OrderRosterParser.parse(raw);
            if (roster.getLines().size() >= 2) {
                if (!mentionsMember(raw)) {
                    roster.setMemberName("");
                    roster.setMemberMobile("");
                }
                return roster;
            }
        }
        if (textParser.looksLikeOrderText(raw) && (spreadsheet == null || spreadsheet.length == 0)) {
            OrderBatch labeled = textParser.parse(raw);
            if (!labeled.getLines().isEmpty()) {
                if (!mentionsMember(raw)) {
                    labeled.setMemberName("");
                    labeled.setMemberMobile("");
                }
                return labeled;
            }
        }
        OrderBatch batch = new OrderBatch();
        if (batch.getLines().isEmpty() && StringUtils.hasText(raw)) {
            OrderBatch rule = textParser.parse(raw);
            if (!rule.getLines().isEmpty() || StringUtils.hasText(rule.getMemberName())
                    || StringUtils.hasText(rule.getMemberMobile())) {
                batch = rule;
            }
        }
        if (spreadsheet != null && spreadsheet.length > 0 && fileParser != null) {
            try {
                OrderBatch sheet = fileParser.parseOrderBatch(spreadsheet);
                if (sheet.getLines() != null && !sheet.getLines().isEmpty()) {
                    batch = sheet;
                }
            } catch (Exception ignored) {
                // 表格解析失败时保留前面的识别结果
            }
        }
        if (batch.getLines().isEmpty() && StringUtils.hasText(raw)) {
            OrderBatch loose = OrderLooseListParser.parse(raw);
            if (!loose.getLines().isEmpty()) {
                batch = loose;
            }
        }
        if (StringUtils.hasText(raw) && looksLikePhotoTable(raw)) {
            OrderBatch photo = OrderPhotoTableParser.parse(raw);
            if (!photo.getLines().isEmpty()
                    && (batch.getLines().isEmpty() || productCount(photo) > productCount(batch))) {
                batch = photo;
            }
        }
        if (!mentionsMember(raw)) {
            batch.setMemberName("");
            batch.setMemberMobile("");
        }
        return batch;
    }

    /** 无表头截图表格才走这里，避免把「订羊」这类清单改成商品名「1只」。 */
    private static boolean looksLikePhotoTable(String raw) {
        return raw.contains("单独") || raw.contains("盒");
    }

    private static int productCount(OrderBatch batch) {
        if (batch == null || batch.getLines() == null) {
            return 0;
        }
        int n = 0;
        for (OrderLine line : batch.getLines()) {
            if (line != null && StringUtils.hasText(line.getProductName())) {
                n++;
            }
        }
        return n;
    }

    static List<String> missingOf(OrderBatch batch) {
        LinkedHashSet<String> missing = new LinkedHashSet<>();
        List<OrderLine> lines = batch == null || batch.getLines() == null ? List.of() : batch.getLines();
        if (lines.isEmpty()) {
            missing.add("发货人");
            missing.add("发货人电话");
            missing.add("收货人");
            missing.add("收货人电话");
            missing.add("收货人地址");
            missing.add("商品名称");
            missing.add("商品数量");
            missing.add("营业员");
        } else {
            OrderLine head = lines.get(0);
            if (!StringUtils.hasText(head.getSenderName())) {
                missing.add("发货人");
            }
            if (!phoneOk(head.getSenderMobile())) {
                missing.add("发货人电话");
            }
            int receiverNo = 0;
            String lastKey = null;
            for (OrderLine line : lines) {
                String key = receiverKey(line);
                if (!key.equals(lastKey)) {
                    receiverNo++;
                    String who = StringUtils.hasText(line.getReceiverName())
                            ? line.getReceiverName() : ("第" + receiverNo + "位收货人");
                    if (!StringUtils.hasText(line.getReceiverName())) {
                        missing.add(who + "的姓名");
                    }
                    if (!phoneOk(line.getReceiverMobile())) {
                        missing.add(who + "的电话");
                    }
                    if (!StringUtils.hasText(addressOf(line))) {
                        missing.add(who + "的地址");
                    }
                    lastKey = key;
                }
                if (!StringUtils.hasText(line.getProductName())) {
                    missing.add("商品名称");
                } else if (needsProductConfirm(line)) {
                    missing.add(productConfirmAsk(line));
                } else if (!line.isQuantityStated()) {
                    missing.add(line.getProductName().trim() + "的数量");
                } else if (line.getQuantity() == null || line.getQuantity().compareTo(BigDecimal.ZERO) <= 0) {
                    missing.add(line.getProductName().trim() + "的数量");
                }
            }
        }
        if (batch == null || (!StringUtils.hasText(batch.getMemberName()) && !phoneOk(batch.getMemberMobile()))) {
            missing.add("会员（积分到）");
        }
        if (!hasSales(batch)) {
            missing.add("营业员");
        }
        return new ArrayList<>(missing);
    }

    private static boolean needsProductConfirm(OrderLine line) {
        String note = line.getGoodsMatchNote();
        return note != null && note.startsWith("待确认：");
    }

    private static String productConfirmAsk(OrderLine line) {
        String note = line.getGoodsMatchNote();
        return note.substring("待确认：".length()).trim();
    }

    private static boolean isProductConfirm(String item) {
        return item != null && (item.contains("具体是哪种商品") || item.contains("请发具体商品名称"));
    }

    private void finish(OrderBatch batch, List<String> manualNotes, String orderText) {
        if (batch.getLines() == null) {
            return;
        }
        if (addressEngine != null && StringUtils.hasText(orderText)) {
            addressEngine.fillDroppedByModel(batch, orderText);
        }
        Map<OrderLine, BigDecimal> priceBefore = new IdentityHashMap<>();
        for (OrderLine line : batch.getLines()) {
            if (!StringUtils.hasText(line.getOriginalProductName())) {
                line.setOriginalProductName(line.getProductName());
            }
            priceBefore.put(line, line.getUnitPrice());
        }
        addressEngine.enrichAll(batch);
        completeProductShorthand(batch);
        OrderProductSummaryCatalog.applyCollectedName(batch);
        OrderRetailExtras.dropConsumed(batch);
        stampSalesperson(batch);
        List<String> sheetNotes = new ArrayList<>();
        List<String> rowNotes = new ArrayList<>();
        splitCollected(manualNotes, sheetNotes, rowNotes);
        if (StringUtils.hasText(batch.getSalesperson())
                && sheetNotes.stream().noneMatch(item -> item.startsWith("营业员"))) {
            sheetNotes.add("营业员 " + batch.getSalesperson().trim());
        }
        batch.setDisplayCollected(String.join("\n", sheetNotes));
        String rowShared = String.join("；", rowNotes);
        String lastKey = null;
        for (OrderLine line : batch.getLines()) {
            StringBuilder sb = new StringBuilder();
            append(sb, OrderShipExcelReply.remarkOf(line));
            BigDecimal before = priceBefore.get(line);
            if (before == null && line.getUnitPrice() != null) {
                append(sb, "自动补：单价 " + line.getUnitPrice().stripTrailingZeros().toPlainString());
            }
            if (line.isAutoQuantity()) {
                append(sb, "自动补：数量按1");
            }
            String key = receiverKey(line);
            if (!key.equals(lastKey)) {
                append(sb, rowShared);
                lastKey = key;
            }
            line.setDisplayInfoRemark(sb.toString().replace("手动收集", ""));
        }
    }

    /** 发货人、会员、积分到整单只有一份，放到确认图最上面；其余仍留在行内信息备注。 */
    private static void splitCollected(List<String> notes, List<String> sheetNotes, List<String> rowNotes) {
        String sender = "";
        String senderPhone = "";
        String member = "";
        String points = "";
        String sales = "";
        if (notes != null) {
            for (String note : notes) {
                String text = note == null ? "" : note.replace("手动收集：", "").replace("手动收集:", "").trim();
                if (!StringUtils.hasText(text)) {
                    continue;
                }
                if (text.startsWith("发货人电话")) {
                    senderPhone = text.substring("发货人电话".length()).trim();
                } else if (text.startsWith("发货人")) {
                    sender = text.substring("发货人".length()).trim();
                } else if (text.startsWith("会员")) {
                    member = text.substring("会员".length()).trim();
                } else if (text.startsWith("积分到")) {
                    points = text.substring("积分到".length()).trim();
                } else if (text.startsWith("营业员") || text.startsWith("销售")) {
                    sales = text.replaceFirst("^(营业员|销售员|销售)", "").trim();
                } else {
                    rowNotes.add(text);
                }
            }
        }
        if (StringUtils.hasText(sender) || StringUtils.hasText(senderPhone)) {
            sheetNotes.add(("发货人 " + sender + " " + senderPhone).replaceAll("\\s+", " ").trim());
        }
        if (StringUtils.hasText(member) || StringUtils.hasText(points)) {
            sheetNotes.add(("积分到 " + member + " " + points).replaceAll("\\s+", " ").trim());
        }
        if (StringUtils.hasText(sales)) {
            sheetNotes.add("营业员 " + sales);
        }
    }

    /** 大客户清单：发货人、电话、会员、商品整单共用；没写数量按 1。某行单独标了商品则保留。 */
    private void shareBigCustomer(OrderBatch batch, String corpus) {
        if (batch == null || batch.getLines() == null || batch.getLines().isEmpty()) {
            return;
        }
        String senderName = "";
        String senderPhone = "";
        java.util.LinkedHashSet<String> products = new java.util.LinkedHashSet<>();
        for (OrderLine line : batch.getLines()) {
            if (!StringUtils.hasText(senderName) && StringUtils.hasText(line.getSenderName())) {
                senderName = line.getSenderName().trim();
            }
            if (!phoneOk(senderPhone) && phoneOk(line.getSenderMobile())) {
                senderPhone = line.getSenderMobile().trim();
            }
            if (StringUtils.hasText(line.getProductName())) {
                products.add(line.getProductName().trim());
            }
        }
        if (!hasSales(batch)) {
            String hintedSales = salesFrom(corpus);
            if (StringUtils.hasText(hintedSales)) {
                setSalesperson(batch, hintedSales);
            }
        } else {
            stampSalesperson(batch);
        }
        String hinted = products.isEmpty() ? productHint(corpus) : "";
        for (OrderLine line : batch.getLines()) {
            if (StringUtils.hasText(senderName) && !StringUtils.hasText(line.getSenderName())) {
                line.setSenderName(senderName);
            }
            if (phoneOk(senderPhone) && !phoneOk(line.getSenderMobile())) {
                line.setSenderMobile(senderPhone);
            }
            if (!StringUtils.hasText(line.getProductName()) && products.size() == 1) {
                String shared = products.iterator().next();
                line.setProductName(shared);
                line.setOriginalProductName(shared);
            } else if (!StringUtils.hasText(line.getProductName()) && StringUtils.hasText(hinted)) {
                line.setProductName(hinted);
                line.setOriginalProductName(hinted);
            }
            if (batch.getLines().size() >= 2 && !line.isQuantityStated()) {
                line.setQuantity(BigDecimal.ONE);
                line.setQuantityStated(true);
                line.setAutoQuantity(true);
            }
        }
    }

    private void completeProductShorthand(OrderBatch batch) {
        if (goodsCodeService == null || batch.getLines() == null) {
            return;
        }
        try {
            goodsCodeService.enrichForShipCopy(batch);
        } catch (Exception ex) {
            batch.setGoodsLookupNote("商品主数据暂不可用：" + (ex.getMessage() == null ? "" : ex.getMessage()));
            return;
        }
        for (OrderLine line : batch.getLines()) {
            String note = line.getGoodsMatchNote() == null ? "" : line.getGoodsMatchNote();
            if (!note.startsWith("多候选") && !note.startsWith("未匹配")) {
                continue;
            }
            if (note.contains("主数据")) {
                continue;
            }
            String source = StringUtils.hasText(line.getOriginalProductName())
                    ? line.getOriginalProductName() : line.getProductName();
            String standard = goodsCodeService.bestStandardName(source);
            if (!StringUtils.hasText(standard) || standard.equals(line.getProductName())) {
                if (note.startsWith("多候选")) {
                    line.setGoodsMatchNote("简称保留");
                }
                continue;
            }
            if (!StringUtils.hasText(line.getOriginalProductName())) {
                line.setOriginalProductName(line.getProductName());
            }
            line.setProductName(standard);
            line.setGoodsMatchNote("简称已补齐");
        }
    }

    private static String productHint(String corpus) {
        if (!StringUtils.hasText(corpus)) {
            return "";
        }
        String fileName = "";
        for (String line : corpus.split("\n")) {
            String text = line == null ? "" : line.trim();
            if (text.startsWith("文件名")) {
                fileName = text;
                break;
            }
        }
        if (!StringUtils.hasText(fileName)) {
            return "";
        }
        if (fileName.contains("牛") && fileName.contains("羊")) {
            return "牛羊肉";
        }
        if (fileName.contains("羊")) {
            return "羊肉";
        }
        if (fileName.contains("牛")) {
            return "牛肉";
        }
        return "";
    }

    private static void mergeFill(OrderBatch base, OrderBatch extra) {
        if (extra == null) {
            return;
        }
        if (!StringUtils.hasText(base.getMemberName()) && StringUtils.hasText(extra.getMemberName())) {
            base.setMemberName(extra.getMemberName());
        }
        if (!phoneOk(base.getMemberMobile()) && phoneOk(extra.getMemberMobile())) {
            base.setMemberMobile(extra.getMemberMobile());
        }
        if (!StringUtils.hasText(base.getPayTime()) && StringUtils.hasText(extra.getPayTime())) {
            base.setPayTime(extra.getPayTime());
        }
        if (!StringUtils.hasText(base.getSalesperson()) && StringUtils.hasText(extra.getSalesperson())) {
            base.setSalesperson(extra.getSalesperson());
        }
        if (extra.getLines() == null || extra.getLines().isEmpty()) {
            return;
        }
        if (base.getLines().isEmpty()) {
            for (OrderLine line : extra.getLines()) {
                base.getLines().add(copyLine(line));
            }
            return;
        }
        for (OrderLine incoming : extra.getLines()) {
            OrderLine hit = match(base.getLines(), incoming);
            if (hit == null) {
                base.getLines().add(copyLine(incoming));
                continue;
            }
            fillLine(hit, incoming);
        }
    }

    private static void fillLine(OrderLine base, OrderLine extra) {
        if (!StringUtils.hasText(base.getSenderName()) && StringUtils.hasText(extra.getSenderName())) {
            base.setSenderName(extra.getSenderName());
        }
        if (!phoneOk(base.getSenderMobile()) && phoneOk(extra.getSenderMobile())) {
            base.setSenderMobile(extra.getSenderMobile());
        }
        if (!StringUtils.hasText(base.getReceiverName()) && StringUtils.hasText(extra.getReceiverName())) {
            base.setReceiverName(extra.getReceiverName());
        }
        if (!phoneOk(base.getReceiverMobile()) && phoneOk(extra.getReceiverMobile())) {
            base.setReceiverMobile(extra.getReceiverMobile());
        }
        if (!StringUtils.hasText(base.getRawAddress()) && StringUtils.hasText(extra.getRawAddress())) {
            base.setRawAddress(extra.getRawAddress());
        }
        if (!StringUtils.hasText(base.getProductName()) && StringUtils.hasText(extra.getProductName())) {
            base.setProductName(extra.getProductName());
            base.setOriginalProductName(extra.getProductName());
        }
        if (!StringUtils.hasText(base.getSalesperson()) && StringUtils.hasText(extra.getSalesperson())) {
            base.setSalesperson(extra.getSalesperson());
        }
        if (!base.isQuantityStated() && extra.isQuantityStated()) {
            base.setQuantity(extra.getQuantity());
            base.setQuantityStated(true);
        }
    }

    static String personName(String name) {
        if (!StringUtils.hasText(name)) {
            return "";
        }
        String text = name.trim();
        int cut = text.length();
        for (String mark : new String[]{"积分到", "会员", "营业员", "销售员", "销售", "发货人", "发件人", "寄件人", "收货人", "收件人", "地址"}) {
            int index = text.indexOf(mark);
            if (index > 0 && index < cut) {
                cut = index;
            }
        }
        return text.substring(0, cut).replaceAll("\\s+", " ").trim();
    }

    private static String stripEmbeddedProducts(String line, List<String> products) {
        Matcher matcher = EMBEDDED_PRODUCT.matcher(line);
        StringBuilder stripped = new StringBuilder();
        while (matcher.find()) {
            products.add(matcher.group(1).trim() + " " + matcher.group(2) + "件");
            matcher.appendReplacement(stripped, " ");
        }
        matcher.appendTail(stripped);
        return stripped.toString();
    }

    private static List<String[]> splitInlineLabels(String line) {
        Matcher matcher = INLINE_LABEL.matcher(line);
        List<int[]> spans = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        while (matcher.find()) {
            spans.add(new int[]{matcher.start(1), matcher.end()});
            labels.add(matcher.group(1));
        }
        if (spans.isEmpty()) {
            return List.of();
        }
        List<String[]> pieces = new ArrayList<>();
        for (int i = 0; i < spans.size(); i++) {
            int valueEnd = i + 1 < spans.size() ? spans.get(i + 1)[0] : line.length();
            pieces.add(new String[]{labels.get(i), line.substring(spans.get(i)[1], valueEnd).trim()});
        }
        return pieces;
    }

    private void applyLoose(OrderBatch batch, String raw) {
        if (!StringUtils.hasText(raw) || batch == null) {
            return;
        }
        String normalized = raw.replace('；', '\n').replace(';', '\n');
        List<String> unlabeled = new ArrayList<>();
        for (String part : normalized.split("\\n")) {
            String line = part == null ? "" : part.trim();
            if (!StringUtils.hasText(line)) {
                continue;
            }
            captureSales(batch, line);
            List<String> embeddedProducts = new ArrayList<>();
            String labeledLine = stripEmbeddedProducts(line, embeddedProducts);
            List<String[]> labeled = splitInlineLabels(labeledLine);
            if (labeled.isEmpty()) {
                unlabeled.add(line);
            } else {
                for (String[] piece : labeled) {
                    applyLabel(batch, piece[0], piece[1]);
                }
                for (String product : embeddedProducts) {
                    setProduct(batch, product);
                }
            }
        }
        for (String line : unlabeled) {
            applyUnlabeled(batch, line);
        }
    }

    /** 追问时只回了区/县名，补进已有地址，不把整段地址换成这两个字。 */
    private static void applyDistrictReply(OrderBatch batch, String text) {
        if (batch == null || batch.getLines() == null || !StringUtils.hasText(text)) {
            return;
        }
        String district = text.trim().replaceAll("\\s+", "");
        if (!district.matches("[\\u4e00-\\u9fa5]{2,8}(?:区|县)")) {
            return;
        }
        for (OrderLine line : batch.getLines()) {
            if (line == null || StringUtils.hasText(line.getDistrict()) || !StringUtils.hasText(line.getRawAddress())) {
                continue;
            }
            String raw = line.getRawAddress().trim();
            if (raw.contains(district)) {
                continue;
            }
            line.setRawAddress(insertDistrict(raw, district));
            line.setFullAddress("");
            line.setDistrict("");
            line.setAddressStatus(OrderAddressStatus.OK);
            line.setAddressNote("");
        }
    }

    private static String insertDistrict(String raw, String district) {
        int city = raw.indexOf("市");
        if (city <= 0 || city > 15) {
            city = -1;
        }
        if (city >= 0) {
            return raw.substring(0, city + 1) + district + raw.substring(city + 1);
        }
        int stem = raw.indexOf("杭州");
        if (stem >= 0) {
            return raw.substring(0, stem + 2) + district + raw.substring(stem + 2);
        }
        return district + raw;
    }

    /** 追问期间业务补了某位收货人的门牌，写回该行地址。 */
    private static void supplementReceiverAddress(OrderBatch batch, String text) {
        if (batch.getLines() == null || !StringUtils.hasText(text)) {
            return;
        }
        for (String lineText : text.split("\\R")) {
            String row = lineText.trim();
            if (!row.matches(".*(号|栋|幢|室|单元|楼).*")) {
                continue;
            }
            for (OrderLine line : batch.getLines()) {
                String name = line.getReceiverName() == null ? "" : line.getReceiverName().trim();
                if (name.length() < 2 || !row.contains(name)) {
                    continue;
                }
                String tail = row.substring(row.indexOf(name) + name.length()).trim();
                tail = tail.replaceAll("^[的地址:：\\s]+", "");
                if (!tail.matches(".*(号|栋|幢|室|单元|楼).*") || tail.length() > 80) {
                    continue;
                }
                String raw = line.getRawAddress() == null ? "" : line.getRawAddress();
                if (!raw.contains(tail)) {
                    line.setRawAddress(raw + tail);
                    line.setFullAddress("");
                    line.setAddressStatus(OrderAddressStatus.OK);
                    line.setAddressNote("");
                }
            }
        }
    }

    private void applyLabel(OrderBatch batch, String label, String value) {
        if (!StringUtils.hasText(value) && !label.contains("数量")) {
            return;
        }
        switch (label) {
            case "发货人", "发件人", "寄件人" -> {
                String[] nm = OrderAddressEngine.splitNameMobile(value);
                String name = personName(nm[0]);
                if (StringUtils.hasText(name)) {
                    setSenderName(batch, name);
                }
                if (phoneOk(nm[1])) {
                    setSenderMobile(batch, nm[1]);
                }
            }
            case "发货人电话", "发件人电话", "寄件人电话" -> {
                String phone = firstPhone(value);
                if (phoneOk(phone)) {
                    setSenderMobile(batch, phone);
                }
            }
            case "收货人", "收件人" -> {
                String[] nm = OrderAddressEngine.splitNameMobile(value);
                OrderLine line = firstOpenReceiver(batch);
                if (StringUtils.hasText(nm[0])) {
                    line.setReceiverName(nm[0]);
                }
                if (phoneOk(nm[1])) {
                    line.setReceiverMobile(nm[1]);
                }
            }
            case "收货人电话", "收件人电话" -> {
                String phone = firstPhone(value);
                if (phoneOk(phone)) {
                    firstOpenReceiver(batch).setReceiverMobile(phone);
                }
            }
            case "地址", "收货地址", "邮寄地址" -> {
                if (StringUtils.hasText(value)) {
                    OrderLine line = firstOpenAddress(batch);
                    line.setRawAddress(value);
                    line.setFullAddress("");
                    line.setAddressStatus(OrderAddressStatus.OK);
                    line.setAddressNote("");
                }
            }
            case "积分到", "会员" -> {
                String[] nm = OrderAddressEngine.splitNameMobile(value);
                String name = personName(nm[0]);
                if (StringUtils.hasText(name)) {
                    batch.setMemberName(name);
                }
                if (phoneOk(nm[1])) {
                    batch.setMemberMobile(nm[1]);
                } else if (!StringUtils.hasText(nm[0]) && phoneOk(firstPhone(value))) {
                    batch.setMemberMobile(firstPhone(value));
                }
            }
            case "营业员", "销售员", "销售" -> {
                String name = salesName(value);
                if (StringUtils.hasText(name)) {
                    setSalesperson(batch, name);
                } else if ("销售".equals(label) && StringUtils.hasText(value)) {
                    setProduct(batch, "销售" + value.trim());
                }
            }
            case "商品", "产品", "品名", "商品名称" -> setProduct(batch, value);
            case "数量", "商品数量" -> setQuantity(batch, value);
            default -> {
                // 标签已在正则里列全
            }
        }
    }

    private void applyUnlabeled(OrderBatch batch, String text) {
        List<String> gaps = missingOf(batch);
        String hintedSales = salesFrom(text);
        if (StringUtils.hasText(hintedSales)) {
            setSalesperson(batch, hintedSales);
            String compact = text.replaceAll("\\s+", "");
            if (compact.matches("(?:营业员|销售员|销售)[:：]?[\\u4e00-\\u9fa5A-Za-z]{2,8}")) {
                return;
            }
        }
        Matcher qtyLine = QTY_LINE.matcher(text);
        if (qtyLine.matches()) {
            setProduct(batch, text);
            return;
        }
        boolean productAsk = gaps.stream().anyMatch(OrderShipDraftService::isProductConfirm);
        if (productAsk && gaps.stream().allMatch(item -> isProductConfirm(item) || item.contains("数量"))
                && !PHONE.matcher(text).find()
                && !text.contains("省") && !text.contains("市") && !text.contains("区") && !text.contains("县")
                && text.length() <= 40) {
            setProduct(batch, text);
            return;
        }
        if (!PHONE.matcher(text).find() && text.length() <= 16
                && !text.contains("省") && !text.contains("市") && !text.contains("区") && !text.contains("县")) {
            setProduct(batch, text);
            return;
        }
        Matcher qtyOnly = QTY_ONLY.matcher(text);
        if (qtyOnly.matches() && gaps.stream().anyMatch(item -> item.contains("数量"))) {
            setQuantity(batch, text);
            return;
        }
        String[] nm = OrderAddressEngine.splitNameMobile(text);
        boolean name = StringUtils.hasText(nm[0]) && !phoneOk(nm[0]);
        boolean phone = phoneOk(nm[1]);
        if (gaps.size() == 1) {
            String only = gaps.get(0);
            if (only.equals("发货人") && name) {
                setSenderName(batch, nm[0]);
            } else if (only.equals("发货人电话") && (phone || phoneOk(firstPhone(text)))) {
                setSenderMobile(batch, phone ? nm[1] : firstPhone(text));
            } else if (only.contains("姓名") && name) {
                firstOpenReceiver(batch).setReceiverName(nm[0]);
            } else if (only.contains("电话") && only.contains("收") && (phone || phoneOk(firstPhone(text)))) {
                firstOpenReceiver(batch).setReceiverMobile(phone ? nm[1] : firstPhone(text));
            } else if (only.contains("地址")) {
                OrderLine line = firstOpenAddress(batch);
                line.setRawAddress(text);
                line.setFullAddress("");
                line.setAddressStatus(OrderAddressStatus.OK);
            } else if (only.contains("会员") && name) {
                batch.setMemberName(nm[0]);
            } else if (only.contains("积分到") && (phone || phoneOk(firstPhone(text)))) {
                batch.setMemberMobile(phone ? nm[1] : firstPhone(text));
            } else if (only.equals("商品名称") || isProductConfirm(only)) {
                setProduct(batch, text);
            }
            return;
        }
        boolean senderOpen = gaps.contains("发货人") || gaps.contains("发货人电话");
        boolean receiverOpen = gaps.stream().anyMatch(item -> item.contains("收货人") || item.endsWith("的姓名") || item.endsWith("的电话"));
        if (senderOpen && !receiverOpen && name) {
            setSenderName(batch, nm[0]);
        }
        if (gaps.contains("发货人电话") && phone && !receiverOpen) {
            setSenderMobile(batch, nm[1]);
        }
        boolean memberOpen = gaps.stream().anyMatch(item -> item.contains("会员") || item.contains("积分"));
        if (memberOpen && !senderOpen && !receiverOpen && (name || phone)) {
            if (name) {
                batch.setMemberName(personName(nm[0]));
            }
            if (phone) {
                batch.setMemberMobile(nm[1]);
            } else if (phoneOk(firstPhone(text))) {
                batch.setMemberMobile(firstPhone(text));
            }
        }
    }

    private static List<String> diffNotes(OrderBatch before, OrderBatch after) {
        List<String> notes = new ArrayList<>();
        OrderLine beforeHead = first(before);
        OrderLine afterHead = first(after);
        String beforeSender = beforeHead == null ? "" : beforeHead.getSenderName();
        String afterSender = afterHead == null ? "" : afterHead.getSenderName();
        if (!same(beforeSender, afterSender) && StringUtils.hasText(afterSender)) {
            notes.add("手动收集：发货人 " + afterSender.trim());
        }
        String beforeSenderPhone = beforeHead == null ? "" : beforeHead.getSenderMobile();
        String afterSenderPhone = afterHead == null ? "" : afterHead.getSenderMobile();
        if (!same(beforeSenderPhone, afterSenderPhone) && phoneOk(afterSenderPhone)) {
            notes.add("手动收集：发货人电话 " + afterSenderPhone.trim());
        }
        if (!same(before.getMemberName(), after.getMemberName()) && StringUtils.hasText(after.getMemberName())) {
            notes.add("手动收集：会员 " + after.getMemberName().trim());
        }
        if (!same(before.getMemberMobile(), after.getMemberMobile()) && phoneOk(after.getMemberMobile())) {
            notes.add("手动收集：积分到 " + after.getMemberMobile().trim());
        }
        if (!same(before.getSalesperson(), after.getSalesperson()) && StringUtils.hasText(after.getSalesperson())) {
            notes.add("手动收集：营业员 " + after.getSalesperson().trim());
        }
        Set<OrderLine> used = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        List<OrderLine> previous = before.getLines() == null ? List.of() : before.getLines();
        for (OrderLine line : after.getLines()) {
            OrderLine old = matchUnused(previous, line, used);
            if (old == null) {
                if (StringUtils.hasText(line.getReceiverName())) {
                    notes.add("手动收集：收货人 " + line.getReceiverName().trim());
                }
                if (phoneOk(line.getReceiverMobile())) {
                    notes.add("手动收集：收货人电话 " + line.getReceiverMobile().trim());
                }
                if (StringUtils.hasText(line.getRawAddress())) {
                    notes.add("手动收集：收货人地址 " + line.getRawAddress().trim());
                }
                if (StringUtils.hasText(line.getProductName())) {
                    notes.add("手动收集：商品名称 " + line.getProductName().trim());
                }
                if (line.isQuantityStated() && line.getQuantity() != null) {
                    notes.add("手动收集：商品数量 " + line.getQuantity().stripTrailingZeros().toPlainString());
                }
                continue;
            }
            used.add(old);
            if (!same(old.getReceiverName(), line.getReceiverName()) && StringUtils.hasText(line.getReceiverName())) {
                notes.add("手动收集：收货人 " + line.getReceiverName().trim());
            }
            if (!same(old.getReceiverMobile(), line.getReceiverMobile()) && phoneOk(line.getReceiverMobile())) {
                notes.add("手动收集：收货人电话 " + line.getReceiverMobile().trim());
            }
            if (!same(old.getRawAddress(), line.getRawAddress()) && StringUtils.hasText(line.getRawAddress())) {
                notes.add("手动收集：收货人地址 " + line.getRawAddress().trim());
            }
            if (!same(old.getProductName(), line.getProductName()) && StringUtils.hasText(line.getProductName())) {
                notes.add("手动收集：商品名称 " + line.getProductName().trim());
            }
            if (line.isQuantityStated() && (!old.isQuantityStated()
                    || old.getQuantity() == null || line.getQuantity() == null
                    || old.getQuantity().compareTo(line.getQuantity()) != 0)) {
                notes.add("手动收集：商品数量 " + (line.getQuantity() == null
                        ? "" : line.getQuantity().stripTrailingZeros().toPlainString()));
            }
        }
        return notes;
    }

    private static void setSenderName(OrderBatch batch, String name) {
        for (OrderLine line : ensureLines(batch)) {
            line.setSenderName(name);
        }
    }

    private static void setSenderMobile(OrderBatch batch, String phone) {
        for (OrderLine line : ensureLines(batch)) {
            line.setSenderMobile(phone);
        }
    }

    private static List<OrderLine> ensureLines(OrderBatch batch) {
        if (batch.getLines().isEmpty()) {
            OrderLine line = new OrderLine();
            line.setSeq(1);
            batch.getLines().add(line);
        }
        return batch.getLines();
    }

    private static OrderLine firstOpenReceiver(OrderBatch batch) {
        for (OrderLine line : ensureLines(batch)) {
            if (!StringUtils.hasText(line.getReceiverName()) || !phoneOk(line.getReceiverMobile())) {
                return line;
            }
        }
        return batch.getLines().get(0);
    }

    private static OrderLine firstOpenAddress(OrderBatch batch) {
        for (OrderLine line : ensureLines(batch)) {
            if (!StringUtils.hasText(line.getRawAddress()) || line.getAddressStatus() == OrderAddressStatus.BLOCK) {
                return line;
            }
        }
        return batch.getLines().get(0);
    }

    private static void setProduct(OrderBatch batch, String value) {
        Matcher qty = QTY_LINE.matcher(value.trim());
        String name = value.trim();
        BigDecimal quantity = null;
        boolean stated = false;
        if (qty.matches()) {
            name = qty.group(1).trim();
            quantity = new BigDecimal(qty.group(2));
            stated = true;
        }
        List<OrderLine> targets = productTargets(batch);
        for (OrderLine target : targets) {
            if (StringUtils.hasText(name)) {
                target.setProductName(name);
                target.setOriginalProductName(name);
                target.setGoodsCode("");
                target.setGoodsMatchNote("");
            }
            if (stated) {
                target.setQuantity(quantity);
                target.setQuantityStated(true);
                target.setAutoQuantity(false);
            }
        }
    }

    /** 整单只有一个商品时，补写的简称作用到每一行；正在追问「具体是哪种商品」的行优先换掉。 */
    private static List<OrderLine> productTargets(OrderBatch batch) {
        List<OrderLine> lines = ensureLines(batch);
        List<OrderLine> confirming = new ArrayList<>();
        for (OrderLine line : lines) {
            if (needsProductConfirm(line)) {
                confirming.add(line);
            }
        }
        if (!confirming.isEmpty()) {
            return confirming;
        }
        List<OrderLine> vague = new ArrayList<>();
        for (OrderLine line : lines) {
            if (OrderGoodsCodeService.normalize(line.getProductName()).length() <= 1) {
                vague.add(line);
            }
        }
        if (!vague.isEmpty()) {
            return vague;
        }
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        for (OrderLine line : lines) {
            if (StringUtils.hasText(line.getProductName())) {
                names.add(line.getProductName().trim());
            }
        }
        List<OrderLine> targets = new ArrayList<>();
        if (names.size() <= 1) {
            targets.addAll(lines);
            return targets;
        }
        for (OrderLine line : lines) {
            if (!StringUtils.hasText(line.getProductName())) {
                targets.add(line);
            }
        }
        if (targets.isEmpty()) {
            targets.add(lines.get(0));
        }
        return targets;
    }

    private static void setQuantity(OrderBatch batch, String value) {
        Matcher matcher = Pattern.compile("(\\d+(?:\\.\\d+)?)").matcher(value);
        if (!matcher.find()) {
            return;
        }
        BigDecimal quantity = new BigDecimal(matcher.group(1));
        List<OrderLine> open = new ArrayList<>();
        for (OrderLine line : ensureLines(batch)) {
            if (!line.isQuantityStated() || line.isAutoQuantity()) {
                open.add(line);
            }
        }
        if (open.isEmpty() && batch.getLines().size() == 1) {
            open.add(batch.getLines().get(0));
        }
        for (OrderLine line : open) {
            line.setQuantity(quantity);
            line.setQuantityStated(true);
            line.setAutoQuantity(false);
        }
    }

    private static OrderLine match(List<OrderLine> lines, OrderLine incoming) {
        return matchUnused(lines, incoming, Set.of());
    }

    private static OrderLine matchUnused(List<OrderLine> lines, OrderLine incoming, Set<OrderLine> used) {
        for (OrderLine line : lines) {
            if (used.contains(line)) {
                continue;
            }
            if (sameReceiver(line, incoming) && same(line.getProductName(), incoming.getProductName())
                    && StringUtils.hasText(line.getProductName())) {
                return line;
            }
        }
        for (OrderLine line : lines) {
            if (used.contains(line)) {
                continue;
            }
            if (sameReceiver(line, incoming)) {
                return line;
            }
        }
        return null;
    }

    private static boolean sameReceiver(OrderLine a, OrderLine b) {
        if (phoneOk(a.getReceiverMobile()) && phoneOk(b.getReceiverMobile())) {
            return a.getReceiverMobile().trim().equals(b.getReceiverMobile().trim());
        }
        return StringUtils.hasText(a.getReceiverName()) && same(a.getReceiverName(), b.getReceiverName());
    }

    private static OrderBatch copyBatch(OrderBatch src) {
        OrderBatch copy = new OrderBatch();
        if (src == null) {
            return copy;
        }
        copy.setPayTime(src.getPayTime());
        copy.setMemberName(src.getMemberName());
        copy.setMemberMobile(src.getMemberMobile());
        copy.setSalesperson(src.getSalesperson());
        copy.setCustomerKind(src.getCustomerKind());
        copy.setFooterRemark(src.getFooterRemark());
        copy.setSheetTitle(src.getSheetTitle());
        OrderRetailExtras.copy(src, copy);
        if (src.getLines() != null) {
            for (OrderLine line : src.getLines()) {
                copy.getLines().add(copyLine(line));
            }
        }
        return copy;
    }

    private static OrderLine copyLine(OrderLine src) {
        OrderLine line = new OrderLine();
        if (src == null) {
            return line;
        }
        line.setSeq(src.getSeq());
        line.setSenderName(src.getSenderName());
        line.setSenderMobile(src.getSenderMobile());
        line.setReceiverName(src.getReceiverName());
        line.setReceiverMobile(src.getReceiverMobile());
        line.setRawAddress(src.getRawAddress());
        line.setFullAddress(src.getFullAddress());
        line.setProductName(src.getProductName());
        line.setOriginalProductName(src.getOriginalProductName());
        line.setQuantity(src.getQuantity());
        line.setQuantityStated(src.isQuantityStated());
        line.setAutoQuantity(src.isAutoQuantity());
        line.setUnitPrice(src.getUnitPrice());
        line.setAmount(src.getAmount());
        line.setRemark(src.getRemark());
        line.setSalesperson(src.getSalesperson());
        line.setGoodsCode(src.getGoodsCode());
        line.setGoodsMatchNote(src.getGoodsMatchNote());
        line.setAddressStatus(src.getAddressStatus());
        line.setAddressNote(src.getAddressNote());
        return line;
    }

    private static void addNotes(List<String> notes, List<String> extra) {
        for (String note : extra) {
            if (StringUtils.hasText(note) && !notes.contains(note)) {
                notes.add(note);
            }
        }
    }

    private static String appendCorpus(String corpus, String text) {
        String base = corpus == null ? "" : corpus.trim();
        String extra = text == null ? "" : text.trim();
        if (!StringUtils.hasText(extra)) {
            return base;
        }
        if (!StringUtils.hasText(base) || base.contains(extra)) {
            return StringUtils.hasText(base) ? base : extra;
        }
        String joined = base + "\n" + extra;
        int cap = 8000;
        return joined.length() <= cap ? joined : joined.substring(joined.length() - cap);
    }

    private static boolean hasSales(OrderBatch batch) {
        if (batch == null) {
            return false;
        }
        if (StringUtils.hasText(salesName(batch.getSalesperson()))) {
            return true;
        }
        if (batch.getLines() == null) {
            return false;
        }
        for (OrderLine line : batch.getLines()) {
            if (line != null && StringUtils.hasText(salesName(line.getSalesperson()))) {
                return true;
            }
        }
        return false;
    }

    /** 整单一份营业员，写到批次和每一行，ERP 按收件人电话查订单时读这一列。 */
    private static void setSalesperson(OrderBatch batch, String value) {
        String name = salesName(value);
        if (batch == null || !StringUtils.hasText(name)) {
            return;
        }
        batch.setSalesperson(name);
        if (batch.getLines() == null) {
            return;
        }
        for (OrderLine line : batch.getLines()) {
            if (line != null) {
                line.setSalesperson(name);
            }
        }
    }

    private static void stampSalesperson(OrderBatch batch) {
        if (batch == null) {
            return;
        }
        String name = salesName(batch.getSalesperson());
        if (!StringUtils.hasText(name) && batch.getLines() != null) {
            for (OrderLine line : batch.getLines()) {
                name = line == null ? "" : salesName(line.getSalesperson());
                if (StringUtils.hasText(name)) {
                    break;
                }
            }
        }
        if (!StringUtils.hasText(name)) {
            if (StringUtils.hasText(batch.getSalesperson())) {
                batch.setSalesperson("");
            }
            return;
        }
        setSalesperson(batch, name);
    }

    private static void captureSales(OrderBatch batch, String line) {
        if (hasSales(batch)) {
            return;
        }
        String found = salesFrom(line);
        if (StringUtils.hasText(found)) {
            setSalesperson(batch, found);
        }
    }

    private static String salesFrom(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        Matcher matcher = Pattern.compile(
                "(?:^|[\\s，,])(?:营业员|销售员|销售)\\s*[:：]?\\s*([\\u4e00-\\u9fa5A-Za-z]{2,8})")
                .matcher("\n" + text);
        while (matcher.find()) {
            String name = salesName(matcher.group(1));
            if (StringUtils.hasText(name)) {
                return name;
            }
        }
        return "";
    }

    /** 营业员是人名。商品名、单号一类不收。 */
    private static String salesName(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        String[] nm = OrderAddressEngine.splitNameMobile(value.trim());
        String name = personName(StringUtils.hasText(nm[0]) ? nm[0] : value.trim());
        name = name.replaceAll("[^\\u4e00-\\u9fa5A-Za-z]", "");
        if (name.length() < 2 || name.length() > 8) {
            return "";
        }
        // 羊小妮这类人名里会有「羊」。只挡商品词，不挡人名。
        if (name.matches(".*(?:全羊|精选|礼盒|羊排|牛排|牛腩).*")
                || name.matches("(?:订单|发货单|表格|商品)")) {
            return "";
        }
        return name;
    }

    private static boolean mentionsMember(String raw) {
        if (!StringUtils.hasText(raw)) {
            return false;
        }
        return raw.contains("积分") || raw.contains("会员") || raw.contains("扣款") || raw.contains("款扣肉票");
    }

    static boolean phoneOk(String value) {
        if (!StringUtils.hasText(value)) {
            return false;
        }
        String digits = value.replaceAll("\\D", "");
        return digits.length() >= 7;
    }

    private static String firstPhone(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        Matcher matcher = PHONE.matcher(text);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static String addressOf(OrderLine line) {
        if (StringUtils.hasText(line.getFullAddress())) {
            return line.getFullAddress();
        }
        return line.getRawAddress() == null ? "" : line.getRawAddress();
    }

    private static String receiverKey(OrderLine line) {
        return (line.getReceiverName() == null ? "" : line.getReceiverName().trim())
                + "|" + (line.getReceiverMobile() == null ? "" : line.getReceiverMobile().trim())
                + "|" + addressOf(line).trim();
    }

    private static OrderLine first(OrderBatch batch) {
        if (batch == null || batch.getLines() == null || batch.getLines().isEmpty()) {
            return null;
        }
        return batch.getLines().get(0);
    }

    private static boolean same(String a, String b) {
        String left = a == null ? "" : a.trim();
        String right = b == null ? "" : b.trim();
        return left.equals(right);
    }

    private static void append(StringBuilder sb, String part) {
        if (!StringUtils.hasText(part)) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append('；');
        }
        sb.append(part.trim());
    }
}
