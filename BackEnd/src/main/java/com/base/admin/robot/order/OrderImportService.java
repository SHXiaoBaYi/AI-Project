package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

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
        OrderBatch merged = OrderWindowMerger.merge(texts, this::parseOnePreferAi);
        return finish(merged);
    }

    public GeneratedFiles generateFromShipSheet(byte[] xlsxBytes) throws Exception {
        OrderBatch batch = shipSheetParser.parse(xlsxBytes);
        return finish(batch);
    }

    /** 单聊：把上一个时间段内已记录的订单生成发货单。 */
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

    /**
     * 汇总本群窗口内订单并出表（上次成功 → 现在；无成功则从进群时间起）。
     * 主动拉取群聊消息，不依赖销售 @ 粘贴；拉群后做 AI 结构化与企得宝商品编码回填。
     */
    public GeneratedFiles generateForGroupWindow(String openConversationId) throws Exception {
        OrderInboxService.WindowLoad loaded = orderInboxService.loadWindowTexts(openConversationId);
        GeneratedFiles files = generateFromWindow(loaded.texts());
        // 拉群失败时把原因带到结果里，避免被「未识别到订单」盖住
        if (!loaded.pullOk() && StringUtils.hasText(loaded.pullNote())
                && !loaded.pullNote().toLowerCase().contains("api is not found")) {
            String base = files.summaryMarkdown() == null ? "" : files.summaryMarkdown();
            String problem = (StringUtils.hasText(base) ? base + "\n" : "")
                    + "**群消息拉取异常：** " + loaded.pullNote();
            return new GeneratedFiles(files.batch(), files.shipSheet(), files.boutiqueErp(), files.coldErp(),
                    files.hasBoutique(), files.hasCold(), problem.trim());
        }
        if (files.batch().getLines().isEmpty() && StringUtils.hasText(loaded.pullNote())
                && !loaded.pullNote().toLowerCase().contains("api is not found")) {
            return new GeneratedFiles(files.batch(), files.shipSheet(), files.boutiqueErp(), files.coldErp(),
                    files.hasBoutique(), files.hasCold(), loaded.pullNote());
        }
        return files;
    }

    /** 业务日产品汇总用：合并 D 14:00～次日 14:00（A 下午 + B 上午）。 */
    public GeneratedFiles generateForGroupDay(String openConversationId, java.time.LocalDate businessDay)
            throws Exception {
        OrderInboxService.DayLoad loaded = orderInboxService.loadDayTexts(openConversationId, businessDay);
        return generateFromWindow(loaded.texts());
    }

    /**
     * 单段文本：规则解析优先；行空或字段残缺时走 AI。
     */
    OrderBatch parseOne(String text) {
        OrderBatch rule = textParser.looksLikeOrderText(text) ? textParser.parse(text) : new OrderBatch();
        boolean needAi = rule.getLines().isEmpty()
                || rule.getLines().stream().anyMatch(l ->
                !StringUtils.hasText(l.getProductName()) || !StringUtils.hasText(l.getRawAddress()));
        if (needAi && textAiAssist != null && textAiAssist.available()) {
            Optional<OrderBatch> ai = textAiAssist.parse(text);
            if (ai.isPresent() && !ai.get().getLines().isEmpty()) {
                copyRemarks(rule, ai.get());
                return ai.get();
            }
        }
        return rule;
    }

    /** 群拉：AI 优先，失败回退规则。 */
    OrderBatch parseOnePreferAi(String text) {
        if (textAiAssist != null && textAiAssist.available()) {
            Optional<OrderBatch> ai = textAiAssist.parse(text);
            if (ai.isPresent() && !ai.get().getLines().isEmpty()) {
                copyRemarks(parseOne(text), ai.get());
                return ai.get();
            }
        }
        return parseOne(text);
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
        addressEngine.enrichAll(batch);
        try {
            goodsCodeService.enrich(batch);
        } catch (Exception ex) {
            batch.setGoodsLookupNote("商品编码回填异常：" + ex.getMessage());
        }
        List<OrderLine> boutique = new ArrayList<>();
        List<OrderLine> cold = new ArrayList<>();
        for (OrderLine line : batch.getLines()) {
            if (!line.importable()) {
                continue;
            }
            if (productClassifier.isColdFresh(line)) {
                cold.add(line);
            } else {
                boutique.add(line);
            }
        }
        if (tradeNoService != null) {
            tradeNoService.assign(boutique, cold);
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
        boolean noImportable = batch.getLines().isEmpty() || batch.importableCount() == 0;
        boolean goodsLookupFailed = StringUtils.hasText(batch.getGoodsLookupNote())
                && (batch.getGoodsLookupNote().contains("失败")
                || batch.getGoodsLookupNote().contains("不可用")
                || batch.getGoodsLookupNote().contains("为空")
                || batch.getGoodsLookupNote().contains("异常"));

        if (blocks.isEmpty() && missingCodes.isEmpty() && !noImportable && !goodsLookupFailed) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("### 生成导入文件需处理\n\n");
        if (noImportable) {
            sb.append("- 无可导入地址行，ERP 表未生成数据行\n");
        }
        if (!blocks.isEmpty()) {
            sb.append("**地址待补：**\n");
            for (String b : blocks) {
                sb.append(b).append("\n");
            }
            sb.append("补全后把完整订单再发到本群，然后 @我「生成导入文件」。\n");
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

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
