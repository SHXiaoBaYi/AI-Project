package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 产品维时段汇总：Excel + 竖屏 PNG。
 */
@Service
@RequiredArgsConstructor
public class OrderProductSummaryService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final OrderProductSummaryExcelWriter excelWriter;
    private final OrderProductSummaryImageRenderer imageRenderer;
    private final OrderGoodsCodeService goodsCodeService;

    public record Files(OrderProductSummarySheet sheet, byte[] excel, byte[] png) {
    }

    public Files build(List<OrderLine> lines, String bizDate, String periodCode) throws Exception {
        String day = StringUtils.hasText(bizDate) ? bizDate.trim() : LocalDate.now().format(DAY);
        String period = StringUtils.hasText(periodCode) ? periodCode.trim().toUpperCase() : "";
        Map<String, String> names = debaoNames(lines);
        OrderProductSummarySheet sheet = OrderProductSummarySheet.fromDebaoNames(lines, day, period, names);
        byte[] excel = excelWriter.write(sheet);
        byte[] png = imageRenderer.renderPng(sheet);
        return new Files(sheet, excel, png);
    }

    public Files build(OrderBatch batch, String bizDate, String periodCode) throws Exception {
        return build(batch == null ? List.of() : batch.getLines(), bizDate, periodCode);
    }

    public Files buildDaily(OrderBatch batch, String bizDate) throws Exception {
        return build(batch, bizDate, "DAY");
    }

    public String excelFileName(String periodLabel) {
        String label = StringUtils.hasText(periodLabel) ? periodLabel.trim() : "报单";
        return "报单-" + label + ".xlsx";
    }

    public String pngFileName(String periodLabel) {
        String label = StringUtils.hasText(periodLabel) ? periodLabel.trim() : "报单";
        return "报单-" + label + ".png";
    }

    private Map<String, String> debaoNames(List<OrderLine> lines) {
        Map<String, String> out = new LinkedHashMap<>();
        if (lines == null || lines.isEmpty() || goodsCodeService == null) {
            return out;
        }
        List<com.base.admin.service.DebaoPopClient.SysGoods> catalog;
        try {
            catalog = goodsCodeService.loadFreshCatalog();
        } catch (Exception ex) {
            return out;
        }
        if (catalog == null || catalog.isEmpty()) {
            return out;
        }
        for (OrderLine line : lines) {
            if (line == null || !StringUtils.hasText(line.getProductName())) {
                continue;
            }
            String raw = line.getProductName().trim();
            if (out.containsKey(raw)) {
                continue;
            }
            String standard = goodsCodeService.standardName(raw, catalog);
            if (StringUtils.hasText(standard)) {
                out.put(raw, standard);
            }
        }
        return out;
    }
}
