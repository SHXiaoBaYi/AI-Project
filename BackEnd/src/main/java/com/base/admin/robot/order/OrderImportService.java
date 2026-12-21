package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class OrderImportService {

    private final OrderTextParser textParser;
    private final OrderShipSheetParser shipSheetParser;
    private final OrderAddressEngine addressEngine;
    private final OrderExcelWriter excelWriter;
    private final OrderProductClassifier productClassifier;
    private final OrderImportConfigService orderImportConfigService;
    private final OrderInboxService orderInboxService;
    private final OrderTextAiAssist textAiAssist;
    private final OrderGoodsCodeService goodsCodeService;

    @Autowired(required = false)
    private OrderTradeNoService tradeNoService;

    public record GeneratedFiles(
            OrderBatch batch,
            byte[] shipSheet,
            byte[] boutiqueErp,
            byte[] coldErp,
            boolean hasBoutique,
            boolean hasCold,
            String summaryMarkdown
    ) {
        /** 兼容旧测试字段名。 */
        public byte[] reviewSheet() {
            return new byte[0];
        }

        public byte[] erpSheet() {
            return boutiqueErp == null ? new byte[0] : boutiqueErp;
        }
    }

    public boolean looksLikeOrderText(String text) {
        return textParser.looksLikeOrderText(text);
    }

    /**
     * 发货单单聊：补全地址和标准品名后，回一段可直接复制到下单群的订单文字。
     * orderText 只含订单正文；reply 在正文后附一句能不能直接贴。
     */
    public record ShipCopy(String orderText, String reply, List<String> issues) {
        public ShipCopy(String orderText, String reply) {
            this(orderText, reply, List.of());
        }
    }

    /** 一条消息里可能有多笔订单（多个发件人，或多张图）。逐笔补全后合成一段可复制正文。 */
    public ShipCopy completeMessages(List<String> rawTexts) {
        List<String> orders = new ArrayList<>();
        List<String> issues = new ArrayList<>();
        if (rawTexts != null) {
            for (String raw : rawTexts) {
                if (!StringUtils.hasText(raw)) {
                    continue;
                }
                List<String> blocks = OrderFileContentParser.splitBlocks(raw);
                if (blocks.isEmpty()) {
                    blocks = List.of(raw.trim());
                }
                for (String block : blocks) {
                    if (!StringUtils.hasText(block)) {
                        continue;
                    }
                    ShipCopy one = completeForCopy(block);
                    if (!StringUtils.hasText(one.orderText())) {
                        continue;
                    }
                    orders.add(one.orderText());
                    if (one.issues() != null) {
                        issues.addAll(one.issues());
                    }
                }
            }
        }
        if (orders.isEmpty()) {
            return new ShipCopy("", "没识别出订单。请按「收件人、地址、产品」再发一次，或发清晰的订单截图。");
        }
        String orderText = String.join("\n\n", orders);
        StringBuilder reply = new StringBuilder(orderText);
        if (issues.isEmpty()) {
            reply.append("\n\n产品和地址已齐，可直接复制以上内容到下单群。并@小灵通");
            if (orders.size() > 1) {
                reply.append("共 ").append(orders.size()).append(" 笔。");
            }
        } else {
            reply.append("\n\n以上是已补全的订单");
            if (orders.size() > 1) {
                reply.append("（共 ").append(orders.size()).append(" 笔）");
            }
            reply.append("。还缺这些，补上后再复制到下单群：");
            for (String issue : issues) {
                reply.append("\n- ").append(issue);
            }
        }
        return new ShipCopy(orderText, reply.toString().trim(), issues);
    }

    public ShipCopy completeForCopy(String text) {
        OrderBatch batch = parseOne(text);
        if (batch.getLines().isEmpty()) {
            return new ShipCopy("", "没识别出订单。请按「收件人、地址、产品」再发一次。");
        }
        addressEngine.enrichAll(batch);
        try {
            goodsCodeService.enrichForShipCopy(batch);
        } catch (Exception ex) {
            batch.setGoodsLookupNote("商品主数据暂不可用：" + (ex.getMessage() == null ? "" : ex.getMessage()));
        }
        OrderProductSummaryCatalog.applyCollectedName(batch);
        OrderRetailExtras.dropConsumed(batch);
        String orderText = formatCopyText(batch);
        List<String> issues = new ArrayList<>();
        for (OrderLine line : batch.getLines()) {
            if (line.getAddressStatus() == OrderAddressStatus.BLOCK) {
                issues.add("地址：" + nullToEmpty(line.getReceiverName()) + " "
                        + nullToEmpty(line.getAddressNote()));
            }
            String note = nullToEmpty(line.getGoodsMatchNote());
            if (note.startsWith("未匹配") && !note.contains("主数据")) {
                issues.add("产品：「" + nullToEmpty(line.getProductName()) + "」没有对上标准品名");
            } else if (note.startsWith("多候选")) {
                issues.add("产品：「" + nullToEmpty(line.getProductName()) + "」有多个标准品名，请写全称");
            } else if ("无品名".equals(note)) {
                issues.add("产品：有一行没有品名");
            }
        }
        StringBuilder reply = new StringBuilder(orderText);
        if (issues.isEmpty()) {
            reply.append("\n\n产品和地址已齐，可直接复制以上内容到下单群。并@小灵通");
            if (catalogSoftFail(batch)) {
                reply.append("品名暂按原文，商品库暂时没连上。");
            }
        } else {
            reply.append("\n\n以上是已补全的订单。还缺这些，补上后再复制到下单群：");
            for (String issue : issues) {
                reply.append("\n- ").append(issue);
            }
        }
        return new ShipCopy(orderText, reply.toString().trim(), issues);
    }

    private static boolean catalogSoftFail(OrderBatch batch) {
        String note = batch.getGoodsLookupNote() == null ? "" : batch.getGoodsLookupNote();
        return note.contains("失败") || note.contains("不可用") || note.contains("为空") || note.contains("异常");
    }

    /** 下单群能直接解析的正文：地址用补全后的全称，品名用已替换的标准名。 */
    static String formatCopyText(OrderBatch batch) {
        if (batch == null || batch.getLines().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        String lastSender = null;
        String lastReceiver = null;
        int idx = 0;
        for (OrderLine line : batch.getLines()) {
            if (line == null) {
                continue;
            }
            String senderKey = nullToEmpty(line.getSenderName()) + "|" + nullToEmpty(line.getSenderMobile());
            if (!senderKey.equals(lastSender)) {
                if (StringUtils.hasText(line.getSenderName()) || StringUtils.hasText(line.getSenderMobile())) {
                    sb.append("发件人：").append(nullToEmpty(line.getSenderName()))
                            .append(nullToEmpty(line.getSenderMobile())).append('\n');
                }
                lastSender = senderKey;
                lastReceiver = null;
            }
            String address = StringUtils.hasText(line.getFullAddress())
                    ? line.getFullAddress() : nullToEmpty(line.getRawAddress());
            String receiverKey = nullToEmpty(line.getReceiverName()) + "|" + nullToEmpty(line.getReceiverMobile())
                    + "|" + address;
            if (!receiverKey.equals(lastReceiver)) {
                idx++;
                sb.append("收件人").append(idx).append("：")
                        .append(nullToEmpty(line.getReceiverName()))
                        .append(nullToEmpty(line.getReceiverMobile())).append('\n');
                sb.append("地址：").append(address).append('\n');
                sb.append("产品：\n");
                lastReceiver = receiverKey;
            }
            if (StringUtils.hasText(line.getProductName())) {
                sb.append(line.getProductName().trim()).append(' ')
                        .append(qtyPlain(line.getQuantity())).append("件\n");
            }
            if (StringUtils.hasText(line.getRemark()) && !noteAlreadyKept(batch, line.getRemark())) {
                sb.append("备注：").append(line.getRemark().trim()).append('\n');
            }
        }
        if (StringUtils.hasText(batch.getFooterRemark()) && !noteAlreadyKept(batch, batch.getFooterRemark())) {
            sb.append("备注：").append(batch.getFooterRemark().trim()).append('\n');
        }
        for (String note : batch.getKeptNotes()) {
            if (StringUtils.hasText(note)) {
                sb.append(note.trim()).append('\n');
            }
        }
        if (StringUtils.hasText(batch.getPayTime()) && !OrderRetailExtras.keptOriginalPay(batch)) {
            String pay = batch.getPayTime().trim();
            if (pay.startsWith("款")) {
                sb.append(pay).append('\n');
            } else {
                sb.append("款已付：").append(pay).append('\n');
            }
        }
        if ((StringUtils.hasText(batch.getMemberMobile()) || StringUtils.hasText(batch.getMemberName()))
                && !OrderRetailExtras.keptOriginalMemberLabel(batch)) {
            sb.append("积分到：").append(nullToEmpty(batch.getMemberName()))
                    .append(nullToEmpty(batch.getMemberMobile())).append('\n');
        }
        if (StringUtils.hasText(batch.getSalesperson())) {
            sb.append("营业员：").append(batch.getSalesperson()).append('\n');
        }
        return sb.toString().trim();
    }

    /** 原文里已经原样带回的句子，不再包一层「备注：」重复打出来。 */
    private static boolean noteAlreadyKept(OrderBatch batch, String remark) {
        if (batch == null || !StringUtils.hasText(remark)) {
            return false;
        }
        String wanted = remark.trim();
        for (String note : batch.getKeptNotes()) {
            if (note != null && wanted.equals(note.trim())) {
                return true;
            }
        }
        return false;
    }

    private static String qtyPlain(BigDecimal q) {
        if (q == null) {
            return "1";
        }
        return q.stripTrailingZeros().toPlainString();
    }

    public GeneratedFiles generateFromText(String text) throws Exception {
        OrderBatch batch = parseOne(text);
        return finish(batch);
    }

    public GeneratedFiles generateFromTexts(List<String> texts) throws Exception {
        return generateFromTexts(texts, false);
    }

    /**
     * @param preferAi 群拉场景为 true：有 AI 时优先结构化分析，失败再回退规则解析
     */
    public GeneratedFiles generateFromTexts(List<String> texts, boolean preferAi) throws Exception {
        List<OrderBatch> parts = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String text : texts) {
            if (!StringUtils.hasText(text)) {
                continue;
            }
            String key = text.trim();
            if (!seen.add(key)) {
                continue;
            }
            OrderBatch part = preferAi ? parseOnePreferAi(key) : parseOne(key);
            if (part.getLines().isEmpty()) {
                continue;
            }
            parts.add(part);
        }
        OrderBatch merged = OrderTextAiAssist.merge(parts);
        return finish(merged);
    }

    /** 窗口内多条订单合并：不同收件人都保留，同一收件人以后来的完整订单或修改为准。 */
    GeneratedFiles generateFromWindow(List<String> texts) throws Exception {
        return generateFromWindow(texts, null, "");
    }

    GeneratedFiles generateFromWindow(List<String> texts, String periodCode) throws Exception {
        return generateFromWindow(texts, null, periodCode);
    }

    GeneratedFiles generateFromWindow(List<String> texts, List<java.time.LocalDateTime> collectedAt, String periodCode)
            throws Exception {
        return generateFromWindow(texts, collectedAt, periodCode, null);
    }

    GeneratedFiles generateFromWindow(List<String> texts, List<java.time.LocalDateTime> collectedAt, String periodCode,
                                      java.time.LocalDate tradeDate) throws Exception {
        return generateFromWindow(texts, collectedAt, periodCode, tradeDate, 1, 1);
    }

    GeneratedFiles generateFromWindow(List<String> texts, List<java.time.LocalDateTime> collectedAt, String periodCode,
                                      java.time.LocalDate tradeDate, int boutiqueStartSeq, int coldStartSeq)
            throws Exception {
        OrderBatch merged = OrderWindowMerger.merge(texts, collectedAt, this::parseOnePreferAi);
        return finish(merged, periodCode, tradeDate, boutiqueStartSeq, coldStartSeq);
    }

    /** 加单时段下一次该用的序号。精品用 AJD/BJD，冷鲜用同一代号加 C。没有记录时从 1 开始。 */
    public int peekAddonSeq(java.time.LocalDate tradeDate, String periodCode) {
        return tradeNoService == null ? 1 : tradeNoService.peekSeq(tradeDate, periodCode);
    }

    /** 导出成功后记下下一次序号。更小的值不会把序号退回去。 */
    public void storeAddonSeq(java.time.LocalDate tradeDate, String periodCode, int nextSeq) {
        if (tradeNoService != null) {
            tradeNoService.storeSeq(tradeDate, periodCode, nextSeq);
        }
    }

    public GeneratedFiles generateFromShipSheet(byte[] xlsxBytes) throws Exception {
        OrderBatch batch = shipSheetParser.parse(xlsxBytes);
        return finish(batch);
    }

    /**
     * 手动出表用的时段结果。有订单时 fromCurrent 为 true 表示取的是当前时段。
     * 两段都没有订单时 range 仍是上一段，正文为空。
     */
    public record PeriodGeneration(GeneratedFiles files, OrderShipPeriod.Range range, boolean fromCurrent) {
    }

    /**
     * 下载 ERP、订单快照、时段产品汇总：先当前时段，没有订单再用上一段。
     */
    public PeriodGeneration generateForCollectedPeriod(String conversationId) throws Exception {
        return generateCollected(conversationId, false);
    }

    /** 发货单单聊手动「生成发货单」：先当前时段，没有订单再用上一段。只出发货单。 */
    public PeriodGeneration generateShipForCollectedPeriod(String conversationId) throws Exception {
        return generateCollected(conversationId, true);
    }

    private PeriodGeneration generateCollected(String conversationId, boolean shipOnly) throws Exception {
        OrderInboxService.PeriodLoad current = orderInboxService.loadCurrentPeriodTexts(conversationId);
        if (current.range() != null) {
            GeneratedFiles files = shipOnly
                    ? generateShipFromTexts(current.texts())
                    : generateFromWindow(current.texts(), current.collectedAt(), current.range().code(),
                    OrderShipPeriod.tradeDate(current.range()));
            if (!files.batch().getLines().isEmpty()) {
                return new PeriodGeneration(attachFileNote(files, current.fileNote()), current.range(), true);
            }
        }
        OrderInboxService.PeriodLoad previous = orderInboxService.loadPreviousPeriodTexts(conversationId);
        String fileNote = firstFileNote(current.fileNote(), previous.fileNote());
        String previousCode = previous.range() == null ? "" : previous.range().code();
        GeneratedFiles files = shipOnly
                ? generateShipFromTexts(previous.texts())
                : generateFromWindow(previous.texts(), previous.collectedAt(), previousCode,
                previous.range() == null ? null : OrderShipPeriod.tradeDate(previous.range()));
        if (files.batch().getLines().isEmpty()) {
            files = new GeneratedFiles(files.batch(), files.shipSheet(), files.boutiqueErp(), files.coldErp(),
                    files.hasBoutique(), files.hasCold(),
                    appendNote("当前时段和上个时段都没有已记录的订单。", fileNote));
        } else if (!shipOnly) {
            files = new GeneratedFiles(files.batch(), files.shipSheet(), files.boutiqueErp(), files.coldErp(),
                    files.hasBoutique(), files.hasCold(),
                    appendNote(appendNote(files.summaryMarkdown(), "当前时段没有已记录的订单，已按上个时段生成。"), fileNote));
        } else {
            files = new GeneratedFiles(files.batch(), files.shipSheet(), files.boutiqueErp(), files.coldErp(),
                    files.hasBoutique(), files.hasCold(),
                    appendNote("当前时段没有已记录的订单，已按上个时段生成。", fileNote));
        }
        return new PeriodGeneration(files, previous.range(), false);
    }

    private static GeneratedFiles attachFileNote(GeneratedFiles files, String fileNote) {
        if (files == null || !StringUtils.hasText(fileNote)) {
            return files;
        }
        return new GeneratedFiles(files.batch(), files.shipSheet(), files.boutiqueErp(), files.coldErp(),
                files.hasBoutique(), files.hasCold(), appendNote(files.summaryMarkdown(), fileNote));
    }

    private static String firstFileNote(String current, String previous) {
        if (StringUtils.hasText(current)) {
            return current.trim();
        }
        return previous == null ? "" : previous.trim();
    }

    private static String appendNote(String summary, String note) {
        if (!StringUtils.hasText(note)) {
            return summary == null ? "" : summary;
        }
        if (!StringUtils.hasText(summary)) {
            return note;
        }
        return summary.trim() + "\n" + note;
    }

    /** 单聊：把上一个时间段内已记录的订单生成发货单。时段调度专用。 */
    public GeneratedFiles generateForPrivatePeriod(String conversationId) throws Exception {
        OrderInboxService.PeriodLoad loaded = orderInboxService.loadPreviousPeriodTexts(conversationId);
        GeneratedFiles files = generateShipFromTexts(loaded.texts());
        if (files.batch().getLines().isEmpty()) {
            String note = "上个时间段（" + loaded.range().label() + "）内没有已记录的订单。";
            return new GeneratedFiles(files.batch(), files.shipSheet(), files.boutiqueErp(), files.coldErp(),
                    files.hasBoutique(), files.hasCold(), note);
        }
        return files;
    }

    /** 只生成发货单，地址按原规则补全后写入，不生成导入文件。 */
    GeneratedFiles generateShipFromTexts(List<String> texts) throws Exception {
        OrderBatch merged = OrderWindowMerger.merge(texts, this::parseOnePreferAi);
        return finishShip(merged);
    }

    public OrderInboxService.PeriodLoad previousPeriodOf(String conversationId) {
        return orderInboxService.loadPreviousPeriodTexts(conversationId);
    }

    public OrderShipPeriod.Range previousPeriodRange(String conversationId) {
        return orderInboxService.previousPeriodRange(conversationId);
    }

    /**
     * 汇总本群「上一段 A/B」窗口内已收录订单并出表（与时段调度、发货单私聊窗口一致）。
     * 主数据源为 @ 收集落库（inbox / 群消息库）；不做「上次成功→现在」扩窗。
     */
    public GeneratedFiles generateForGroupWindow(String openConversationId) throws Exception {
        OrderInboxService.PeriodLoad loaded = orderInboxService.loadPreviousPeriodTexts(openConversationId);
        String periodCode = loaded.range() == null ? "" : loaded.range().code();
        GeneratedFiles files = generateFromWindow(loaded.texts(), loaded.collectedAt(), periodCode,
                loaded.range() == null ? null : OrderShipPeriod.tradeDate(loaded.range()));
        if (files.batch().getLines().isEmpty()) {
            String note = "上个时间段（" + loaded.range().label() + "）内没有已记录的订单。";
            return new GeneratedFiles(files.batch(), files.shipSheet(), files.boutiqueErp(), files.coldErp(),
                    files.hasBoutique(), files.hasCold(), note);
        }
        return files;
    }

    /** 业务日产品汇总用：合并 D 14:00～次日 14:00（B 下午 + A 上午）。 */
    public GeneratedFiles generateForGroupDay(String openConversationId, java.time.LocalDate businessDay)
            throws Exception {
        OrderInboxService.DayLoad loaded = orderInboxService.loadDayTexts(openConversationId, businessDay);
        return generateFromWindow(loaded.texts(), loaded.collectedAt(), "");
    }

    /**
     * 单段文本：先 DeepSeek 识别。模型没有订单行时，再按标签规则拆。
     * 订单模型漏掉地址时，调用补地址模型补全，不把原文地址行写进订单。
     */
    OrderBatch parseOne(String text) {
        if (textAiAssist != null && textAiAssist.available()) {
            Optional<OrderBatch> ai = textAiAssist.parse(text);
            if (ai.isPresent() && !ai.get().getLines().isEmpty()) {
                OrderBatch parsed = ai.get();
                if (textParser != null && textParser.looksLikeOrderText(text)) {
                    OrderBatch rules = textParser.parse(text);
                    int ruleLines = rules.getLines() == null ? 0 : rules.getLines().size();
                    if (keepLabeledMultiOrder(textParser.senderBlockCount(text), ruleLines, parsed.getLines().size())) {
                        OrderRetailExtras.keepFrom(rules, text);
                        return rules;
                    }
                    copyRemarks(rules, parsed);
                    copyBlankSender(rules, parsed);
                    copyBlankMember(rules, parsed);
                    for (OrderLine line : parsed.getLines()) {
                        OrderTextParser.fillMemberNameFromSender(line);
                    }
                }
                if (addressEngine != null) {
                    addressEngine.fillDroppedByModel(parsed, text);
                }
                OrderRetailExtras.keepFrom(parsed, text);
                return parsed;
            }
        }
        if (textParser != null && textParser.looksLikeOrderText(text)) {
            OrderBatch labeled = textParser.parse(text);
            OrderRetailExtras.keepFrom(labeled, text);
            return labeled;
        }
        return new OrderBatch();
    }

    /** 群拉与按时段出 ERP 同一条路径：订单模型拆字段，漏掉的地址交给补地址模型。 */
    OrderBatch parseOnePreferAi(String text) {
        return parseOne(text);
    }

    /**
     * 一条消息里已经有多段发件人，或规则拆出的订单比模型多。
     * 末尾共用的款已付、积分到、营业员必须留在原文规则结果里。
     */
    static boolean keepLabeledMultiOrder(int senderBlocks, int ruleLines, int aiLines) {
        return senderBlocks >= 2 && ruleLines >= 2
                || (ruleLines >= 2 && ruleLines > aiLines);
    }

    /** 模型没带出发货人时，用规则拆出的发货人，避免 ERP 会员名称空着。 */
    static void copyBlankSender(OrderBatch from, OrderBatch to) {
        if (from == null || to == null || from.getLines() == null || to.getLines() == null) {
            return;
        }
        String sharedName = "";
        String sharedMobile = "";
        boolean shared = true;
        boolean seen = false;
        for (OrderLine src : from.getLines()) {
            if (src == null) {
                continue;
            }
            String name = nullToEmpty(src.getSenderName());
            String mobile = nullToEmpty(src.getSenderMobile());
            if (!seen) {
                sharedName = name;
                sharedMobile = mobile;
                seen = true;
            } else if (!sharedName.equals(name) || !sharedMobile.equals(mobile)) {
                shared = false;
            }
        }
        for (OrderLine target : to.getLines()) {
            if (target == null) {
                continue;
            }
            OrderLine src = null;
            for (OrderLine candidate : from.getLines()) {
                if (candidate != null && sameReceiver(candidate, target)) {
                    src = candidate;
                    break;
                }
            }
            String name = src != null ? nullToEmpty(src.getSenderName()) : (shared ? sharedName : "");
            String mobile = src != null ? nullToEmpty(src.getSenderMobile()) : (shared ? sharedMobile : "");
            if (!StringUtils.hasText(target.getSenderName()) && StringUtils.hasText(name)) {
                target.setSenderName(name);
            }
            if (!StringUtils.hasText(target.getSenderMobile()) && StringUtils.hasText(mobile)) {
                target.setSenderMobile(mobile);
            }
        }
    }

    /** 订单模型没写出会员时，沿用规则已经认出的新办会员、积分到。 */
    static void copyBlankMember(OrderBatch from, OrderBatch to) {
        if (from == null || to == null) {
            return;
        }
        if (!StringUtils.hasText(to.getMemberName()) && StringUtils.hasText(from.getMemberName())) {
            to.setMemberName(from.getMemberName().trim());
        }
        if (!StringUtils.hasText(to.getMemberMobile()) && StringUtils.hasText(from.getMemberMobile())) {
            to.setMemberMobile(from.getMemberMobile().trim());
        }
        if (!StringUtils.hasText(to.getSalesperson()) && StringUtils.hasText(from.getSalesperson())) {
            to.setSalesperson(from.getSalesperson().trim());
        }
    }

    private static void copyRemarks(OrderBatch from, OrderBatch to) {
        if (from == null || to == null || from.getLines().isEmpty()) {
            return;
        }
        if (!StringUtils.hasText(to.getFooterRemark()) && StringUtils.hasText(from.getFooterRemark())) {
            to.setFooterRemark(from.getFooterRemark());
        }
        for (OrderLine target : to.getLines()) {
            if (target == null || StringUtils.hasText(target.getRemark())) {
                continue;
            }
            for (OrderLine src : from.getLines()) {
                if (src == null || !StringUtils.hasText(src.getRemark())) {
                    continue;
                }
                if (sameReceiver(src, target) && sameProduct(src, target)) {
                    target.setRemark(src.getRemark());
                    break;
                }
            }
        }
    }

    private static boolean sameReceiver(OrderLine a, OrderLine b) {
        return nullToEmpty(a.getReceiverName()).equals(nullToEmpty(b.getReceiverName()))
                && nullToEmpty(a.getReceiverMobile()).equals(nullToEmpty(b.getReceiverMobile()));
    }

    private static boolean sameProduct(OrderLine a, OrderLine b) {
        String left = nullToEmpty(a.getProductName());
        String right = nullToEmpty(b.getProductName());
        return left.equals(right) || left.contains(right) || right.contains(left);
    }

    private GeneratedFiles finishShip(OrderBatch batch) throws Exception {
        addressEngine.enrichAll(batch);
        byte[] ship = excelWriter.writeShipSheet(batch);
        return new GeneratedFiles(batch, ship, new byte[0], new byte[0], false, false, "");
    }

    private GeneratedFiles finish(OrderBatch batch) throws Exception {
        return finish(batch, "");
    }

    private GeneratedFiles finish(OrderBatch batch, String periodCode) throws Exception {
        return finish(batch, periodCode, null);
    }

    private GeneratedFiles finish(OrderBatch batch, String periodCode, java.time.LocalDate tradeDate) throws Exception {
        return finish(batch, periodCode, tradeDate, 1, 1);
    }

    private GeneratedFiles finish(OrderBatch batch, String periodCode, java.time.LocalDate tradeDate,
                                  int boutiqueStartSeq, int coldStartSeq) throws Exception {
        addressEngine.enrichAll(batch);
        try {
            goodsCodeService.enrich(batch);
        } catch (Exception ex) {
            batch.setGoodsLookupNote("商品编码回填异常：" + ex.getMessage());
        }
        OrderProductSummaryCatalog.applyCollectedName(batch);
        List<OrderLine> boutique = new ArrayList<>();
        List<OrderLine> cold = new ArrayList<>();
        for (OrderLine line : batch.getLines()) {
            if (line == null) {
                continue;
            }
            if (productClassifier.isColdFresh(line)) {
                cold.add(line);
            } else {
                boutique.add(line);
            }
        }
        if (tradeNoService != null) {
            tradeNoService.assign(boutique, cold, periodCode, tradeDate, boutiqueStartSeq, coldStartSeq);
        } else {
            OrderTradeNoService.assignLocal(boutique, cold);
        }
        byte[] ship = excelWriter.writeShipSheet(batch);
        byte[] boutiqueErp = boutique.isEmpty() ? new byte[0] : excelWriter.writeBoutiqueErp(batch, boutique);
        byte[] coldErp = cold.isEmpty() ? new byte[0] : excelWriter.writeColdSfErp(batch, cold);
        return new GeneratedFiles(batch, ship, boutiqueErp, coldErp,
                !boutique.isEmpty(), !cold.isEmpty(), buildSummary(batch, !boutique.isEmpty(), !cold.isEmpty()));
    }

    /**
     * 仅输出问题项；没有任何问题时返回空串（机器人不发结果消息体，只发文件）。
     */
    public String buildSummary(OrderBatch batch, boolean hasBoutique, boolean hasCold) {
        List<String> blocks = new ArrayList<>();
        List<String> missingCodes = new ArrayList<>();
        for (OrderLine line : batch.getLines()) {
            if (line.getAddressStatus() == OrderAddressStatus.BLOCK) {
                blocks.add("- 【" + nullToEmpty(line.getReceiverName()) + " "
                        + nullToEmpty(line.getReceiverMobile()) + "】"
                        + nullToEmpty(line.getAddressNote()));
            }
            if (line.importable() && !StringUtils.hasText(line.getGoodsCode())) {
                missingCodes.add("- 【" + nullToEmpty(line.getReceiverName()) + "】"
                        + nullToEmpty(line.getProductName())
                        + (StringUtils.hasText(line.getGoodsMatchNote())
                        ? "（" + line.getGoodsMatchNote() + "）" : ""));
            }
        }
        boolean goodsLookupFailed = StringUtils.hasText(batch.getGoodsLookupNote())
                && (batch.getGoodsLookupNote().contains("失败")
                || batch.getGoodsLookupNote().contains("不可用")
                || batch.getGoodsLookupNote().contains("为空")
                || batch.getGoodsLookupNote().contains("异常"));

        if (blocks.isEmpty() && missingCodes.isEmpty() && !goodsLookupFailed) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("### 生成导入文件需处理\n\n");
        sb.append("订单已全部写入导出文件。\n");
        if (!blocks.isEmpty()) {
            sb.append("**地址请留意：**\n");
            for (String b : blocks) {
                sb.append(b).append("\n");
            }
        }
        if (!missingCodes.isEmpty()) {
            sb.append("**缺商品编码：**\n");
            for (String m : missingCodes) {
                sb.append(m).append("\n");
            }
        }
        if (goodsLookupFailed) {
            sb.append("**商品主数据：** ").append(batch.getGoodsLookupNote()).append("\n");
        }
        return sb.toString().trim();
    }

    /**
     * 收录的订单全部导出。有地址或数量需要留意时，返回附在回复后面的提示；没有则返回空串。
     */
    public static String exportGapHint(OrderBatch batch, ExportKind kind) {
        if (batch == null || batch.getLines() == null || kind == null) {
            return "";
        }
        int collected = 0;
        List<String> notices = new ArrayList<>();
        for (OrderLine line : batch.getLines()) {
            if (line == null) {
                continue;
            }
            collected++;
            if (!kind.needsNotice(line)) {
                continue;
            }
            notices.add(who(line) + "：" + kind.reason(line));
        }
        if (collected == 0 || notices.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("收录 ").append(collected).append(" 笔，已全部导出。另请留意 ")
                .append(notices.size()).append(" 笔：");
        for (String item : notices) {
            sb.append('\n').append(item);
        }
        return sb.toString();
    }

    /** 定时一起推送三份文件时，把三边的差额合成一条说明。没有差额返回空串。 */
    public static String exportGapText(OrderBatch batch) {
        StringBuilder sb = new StringBuilder();
        appendGap(sb, exportGapHint(batch, ExportKind.ERP));
        appendGap(sb, exportGapHint(batch, ExportKind.REPORT));
        appendGap(sb, exportGapHint(batch, ExportKind.REVIEW));
        return sb.toString().trim();
    }

    private static void appendGap(StringBuilder sb, String gap) {
        if (!StringUtils.hasText(gap)) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append("\n\n");
        }
        sb.append(gap);
    }

    private static String who(OrderLine line) {
        String name = nullToEmpty(line.getReceiverName()).trim();
        String mobile = nullToEmpty(line.getReceiverMobile()).trim();
        if (!StringUtils.hasText(mobile)) {
            mobile = nullToEmpty(line.getReceiverPhone()).trim();
        }
        String who = (name + " " + mobile).trim();
        if (StringUtils.hasText(who)) {
            return who;
        }
        String sender = (nullToEmpty(line.getSenderName()) + " " + nullToEmpty(line.getSenderMobile())).trim();
        return StringUtils.hasText(sender) ? sender : "未写收件人";
    }

    public enum ExportKind {
        ERP {
            @Override
            boolean needsNotice(OrderLine line) {
                return !line.importable();
            }

            @Override
            String reason(OrderLine line) {
                String note = line.getAddressNote() == null ? "" : line.getAddressNote().trim();
                return StringUtils.hasText(note) ? note : "地址不完整";
            }
        },
        REPORT {
            @Override
            boolean needsNotice(OrderLine line) {
                return !positiveQuantity(line);
            }

            @Override
            String reason(OrderLine line) {
                return "数量不是正数，已按 0 计入报单";
            }
        },
        REVIEW {
            @Override
            boolean needsNotice(OrderLine line) {
                return !positiveQuantity(line);
            }

            @Override
            String reason(OrderLine line) {
                return "数量不是正数，已按 0 列入审单";
            }
        };

        abstract boolean needsNotice(OrderLine line);

        abstract String reason(OrderLine line);

        private static boolean positiveQuantity(OrderLine line) {
            return line.getQuantity() == null || line.getQuantity().compareTo(BigDecimal.ZERO) > 0;
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
