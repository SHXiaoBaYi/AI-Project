package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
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
        OrderBatch batch = textParser.parse(text);
        return finish(batch);
    }

    public GeneratedFiles generateFromTexts(List<String> texts) throws Exception {
        OrderBatch merged = new OrderBatch();
        int seqBase = 0;
        Set<String> seen = new LinkedHashSet<>();
        for (String text : texts) {
            if (!StringUtils.hasText(text)) {
                continue;
            }
            String key = text.trim();
            if (!seen.add(key) || !textParser.looksLikeOrderText(key)) {
                continue;
            }
            OrderBatch part = textParser.parse(key);
            if (StringUtils.hasText(part.getPayTime())) {
                merged.setPayTime(part.getPayTime());
            }
            if (StringUtils.hasText(part.getMemberName())) {
                merged.setMemberName(part.getMemberName());
            }
            if (StringUtils.hasText(part.getMemberMobile())) {
                merged.setMemberMobile(part.getMemberMobile());
            }
            if (StringUtils.hasText(part.getSalesperson())) {
                merged.setSalesperson(part.getSalesperson());
            }
            if (StringUtils.hasText(part.getFooterRemark())) {
                merged.setFooterRemark(part.getFooterRemark());
            }
            int maxSeqInPart = 0;
            for (OrderLine line : part.getLines()) {
                OrderLine copy = copyLine(line);
                copy.setSeq(line.getSeq() + seqBase);
                maxSeqInPart = Math.max(maxSeqInPart, line.getSeq());
                merged.getLines().add(copy);
            }
            seqBase += Math.max(maxSeqInPart, 0);
        }
        return finish(merged);
    }

    public GeneratedFiles generateFromShipSheet(byte[] xlsxBytes) throws Exception {
        OrderBatch batch = shipSheetParser.parse(xlsxBytes);
        return finish(batch);
    }

    /**
     * 汇总本群窗口内订单并出表（上次成功 → 现在；无成功则从进群时间起）。
     * 主动拉取群聊消息，不依赖销售 @ 粘贴。
     */
    public GeneratedFiles generateForGroupWindow(String openConversationId) throws Exception {
        OrderInboxService.WindowLoad loaded = orderInboxService.loadWindowTexts(openConversationId);
        GeneratedFiles files = generateFromTexts(loaded.texts());
        String note = loaded.pullNote();
        if (StringUtils.hasText(note)) {
            String summary = files.summaryMarkdown()
                    + "\n**群消息拉取：** " + note
                    + "\n**汇总窗口起点：** " + loaded.windowStart() + "\n";
            return new GeneratedFiles(files.batch(), files.shipSheet(), files.boutiqueErp(), files.coldErp(),
                    files.hasBoutique(), files.hasCold(), summary);
        }
        return files;
    }

    private GeneratedFiles finish(OrderBatch batch) throws Exception {
        addressEngine.enrichAll(batch);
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
        byte[] ship = excelWriter.writeShipSheet(batch);
        byte[] boutiqueErp = boutique.isEmpty() ? new byte[0] : excelWriter.writeBoutiqueErp(batch, boutique);
        byte[] coldErp = cold.isEmpty() ? new byte[0] : excelWriter.writeColdSfErp(batch, cold);
        return new GeneratedFiles(batch, ship, boutiqueErp, coldErp,
                !boutique.isEmpty(), !cold.isEmpty(), buildSummary(batch, !boutique.isEmpty(), !cold.isEmpty()));
    }

    public String buildSummary(OrderBatch batch, boolean hasBoutique, boolean hasCold) {
        int total = batch.getLines().size();
        int ok = batch.importableCount();
        int block = batch.blockedCount();
        StringBuilder sb = new StringBuilder();
        sb.append("### 生成发货单结果\n\n");
        sb.append("- 总行数：").append(total).append("\n");
        sb.append("- 可导入（OK/FIXED）：").append(ok).append("\n");
        sb.append("- 待补地址（BLOCK）：").append(block).append("\n");
        if (StringUtils.hasText(batch.getSalesperson())) {
            sb.append("- 营业员：").append(batch.getSalesperson()).append("\n");
        }
        if (StringUtils.hasText(batch.getPayTime())) {
            sb.append("- 付款时间：").append(batch.getPayTime()).append("\n");
        }
        sb.append("\n已按模板导出：发货单（Sheet3 样式）");
        if (hasBoutique) {
            sb.append("、ERP精品门店导入表");
        }
        if (hasCold) {
            sb.append("、ERP冷鲜顺丰导入表");
        }
        if (ok == 0) {
            sb.append("；**无可导入地址行，ERP 表未生成数据行**");
        }
        sb.append("。\n");
        List<String> blocks = new ArrayList<>();
        for (OrderLine line : batch.getLines()) {
            if (line.getAddressStatus() == OrderAddressStatus.BLOCK) {
                blocks.add("- 【" + nullToEmpty(line.getReceiverName()) + " "
                        + nullToEmpty(line.getReceiverMobile()) + "】"
                        + nullToEmpty(line.getAddressNote()));
            }
        }
        if (!blocks.isEmpty()) {
            sb.append("\n**需销售联系顾客补齐：**\n");
            for (String b : blocks) {
                sb.append(b).append("\n");
            }
            sb.append("\n补全后请把完整订单再发到本群，然后 @我 发送「生成发货单」重新汇总。\n");
        }
        List<String> fixed = new ArrayList<>();
        for (OrderLine line : batch.getLines()) {
            if (line.getAddressStatus() == OrderAddressStatus.FIXED) {
                fixed.add("- 【" + nullToEmpty(line.getReceiverName()) + "】" + nullToEmpty(line.getAddressNote()));
            }
        }
        if (!fixed.isEmpty()) {
            sb.append("\n**已自动补全（请扫一眼）：**\n");
            for (String f : fixed) {
                sb.append(f).append("\n");
            }
        }
        sb.append("\n说明：销售在群里正常粘贴订单即可（无需 @）；@「生成发货单」或每日定时会主动拉取"
                + "「上次成功→现在」（从未成功则从机器人进群时间起）的群消息再出表。"
                + "商品编码/单价若原文没有则留空；核对后再 @「导入ERP」写入企得宝。\n");
        String hint = orderImportConfigService.resolveResultHint();
        if (StringUtils.hasText(hint)) {
            sb.append("\n").append(hint).append("\n");
        }
        return sb.toString();
    }

    private static OrderLine copyLine(OrderLine src) {
        OrderLine line = new OrderLine();
        line.setSeq(src.getSeq());
        line.setSenderName(src.getSenderName());
        line.setSenderMobile(src.getSenderMobile());
        line.setReceiverName(src.getReceiverName());
        line.setReceiverMobile(src.getReceiverMobile());
        line.setRawAddress(src.getRawAddress());
        line.setProvince(src.getProvince());
        line.setCity(src.getCity());
        line.setDistrict(src.getDistrict());
        line.setDetailAddress(src.getDetailAddress());
        line.setFullAddress(src.getFullAddress());
        line.setProductName(src.getProductName());
        line.setQuantity(src.getQuantity());
        line.setUnitPrice(src.getUnitPrice());
        line.setAmount(src.getAmount());
        line.setRemark(src.getRemark());
        line.setGoodsCode(src.getGoodsCode());
        line.setGoodsSpec(src.getGoodsSpec());
        line.setGoodsMatchNote(src.getGoodsMatchNote());
        line.setAddressStatus(src.getAddressStatus());
        line.setAddressNote(src.getAddressNote());
        return line;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
