package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class OrderImportService {

    private final OrderTextParser textParser;
    private final OrderShipSheetParser shipSheetParser;
    private final OrderAddressEngine addressEngine;
    private final OrderExcelWriter excelWriter;
    private final OrderImportConfigService orderImportConfigService;

    public record GeneratedFiles(
            OrderBatch batch,
            byte[] shipSheet,
            byte[] reviewSheet,
            byte[] erpSheet,
            String summaryMarkdown
    ) {
    }

    public boolean looksLikeOrderText(String text) {
        return textParser.looksLikeOrderText(text);
    }

    public GeneratedFiles generateFromText(String text) throws Exception {
        OrderBatch batch = textParser.parse(text);
        return finish(batch);
    }

    public GeneratedFiles generateFromShipSheet(byte[] xlsxBytes) throws Exception {
        OrderBatch batch = shipSheetParser.parse(xlsxBytes);
        return finish(batch);
    }

    private GeneratedFiles finish(OrderBatch batch) throws Exception {
        addressEngine.enrichAll(batch);
        // 本期只拆字段 + 出表；不调企得宝商品接口回填编码/单价（与旧人工导单一致）
        byte[] ship = excelWriter.writeShipSheet(batch);
        byte[] review = excelWriter.writeReviewSheet(batch);
        byte[] erp = excelWriter.writeErpSheet(batch, "XLT");
        return new GeneratedFiles(batch, ship, review, erp, buildSummary(batch));
    }

    public String buildSummary(OrderBatch batch) {
        int total = batch.getLines().size();
        int ok = batch.importableCount();
        int block = batch.blockedCount();
        StringBuilder sb = new StringBuilder();
        sb.append("### 导单结果\n\n");
        sb.append("- 总行数：").append(total).append("\n");
        sb.append("- 可导入（OK/FIXED）：").append(ok).append("\n");
        sb.append("- 待补地址（BLOCK）：").append(block).append("\n");
        if (StringUtils.hasText(batch.getSalesperson())) {
            sb.append("- 营业员：").append(batch.getSalesperson()).append("\n");
        }
        if (StringUtils.hasText(batch.getPayTime())) {
            sb.append("- 付款时间：").append(batch.getPayTime()).append("\n");
        }
        sb.append("\n已发送：规范化发货单、核对汇总表");
        if (ok > 0) {
            sb.append("、ERP精品导入表（仅含可导入行）");
        } else {
            sb.append("；**无可用地址行，未生成可导入 ERP 表内容**");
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
            sb.append("\n补全后请重新 @我 并发送完整订单信息或发货单，回复「重新生成」也可。\n");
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
        sb.append("\n说明：商品编码/单价若原文没有则留空，请按旧习惯人工补全后再导入企得宝。本期不自动写入 ERP。\n");
        String hint = orderImportConfigService.resolveResultHint();
        if (StringUtils.hasText(hint)) {
            sb.append("\n").append(hint).append("\n");
        }
        return sb.toString();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
