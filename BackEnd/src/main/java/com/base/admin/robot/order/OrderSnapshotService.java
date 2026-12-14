package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 订单快照：Excel + 竖屏 PNG；同收货人合并。
 */
@Service
@RequiredArgsConstructor
public class OrderSnapshotService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final OrderSnapshotExcelWriter excelWriter;
    private final OrderSnapshotImageRenderer imageRenderer;

    public record Files(OrderSnapshotSheet sheet, byte[] excel, byte[] png) {
    }

    public Files build(List<OrderLine> lines, String bizDate, String periodCode) throws Exception {
        String day = StringUtils.hasText(bizDate) ? bizDate.trim() : LocalDate.now().format(DAY);
        String period = periodCode == null ? "" : periodCode.trim().toUpperCase();
        OrderSnapshotSheet sheet = OrderSnapshotSheet.fromLines(lines, day, period);
        return new Files(sheet, excelWriter.write(sheet), imageRenderer.renderPng(sheet));
    }

    public Files build(OrderBatch batch, String bizDate, String periodCode) throws Exception {
        return build(batch == null ? List.of() : batch.getLines(), bizDate, periodCode);
    }

    public String excelFileName(String periodLabel) {
        String label = StringUtils.hasText(periodLabel) ? periodLabel.trim() : "订单快照";
        return "订单快照-" + label + ".xlsx";
    }

    public String pngFileName(String periodLabel) {
        String label = StringUtils.hasText(periodLabel) ? periodLabel.trim() : "订单快照";
        return "订单快照-" + label + ".png";
    }
}
