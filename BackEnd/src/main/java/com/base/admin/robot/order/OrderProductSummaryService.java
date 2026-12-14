package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 产品维时段汇总：Excel + 竖屏 PNG。
 */
@Service
@RequiredArgsConstructor
public class OrderProductSummaryService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final OrderProductSummaryExcelWriter excelWriter;
    private final OrderProductSummaryImageRenderer imageRenderer;

    public record Files(OrderProductSummarySheet sheet, byte[] excel, byte[] png) {
    }

    public Files build(List<OrderLine> lines, String bizDate, String periodCode) throws Exception {
        String day = StringUtils.hasText(bizDate) ? bizDate.trim() : LocalDate.now().format(DAY);
        String period = StringUtils.hasText(periodCode) ? periodCode.trim().toUpperCase() : "";
        OrderProductSummarySheet sheet = OrderProductSummarySheet.isDaily(period)
                ? OrderProductSummarySheet.fromLinesDaily(lines, day)
                : OrderProductSummarySheet.fromLines(lines, day, period);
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
        String label = StringUtils.hasText(periodLabel) ? periodLabel.trim() : "产品汇总";
        return "产品汇总-" + label + ".xlsx";
    }

    public String pngFileName(String periodLabel) {
        String label = StringUtils.hasText(periodLabel) ? periodLabel.trim() : "产品汇总";
        return "产品汇总-" + label + ".png";
    }
}
