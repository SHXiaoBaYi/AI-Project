package com.base.admin.robot.order;

import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.util.EnumMap;
import java.util.Map;

/**
 * 产品维时段汇总 Excel（竖表，对齐客服部样式）。
 */
@Component
public class OrderProductSummaryExcelWriter {

    private static final String[] HEADERS = {"产品", "系统单", "A4", "小票"};

    public byte[] write(OrderProductSummarySheet sheetData) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("产品汇总");
            sheet.setColumnWidth(0, 18 * 256);
            sheet.setColumnWidth(1, 10 * 256);
            sheet.setColumnWidth(2, 10 * 256);
            sheet.setColumnWidth(3, 10 * 256);

            CellStyle titleStyle = titleStyle(wb);
            CellStyle periodStyle = periodStyle(wb);
            CellStyle headerStyle = headerStyle(wb);
            CellStyle subHeaderStyle = subHeaderStyle(wb);
            CellStyle qtyStyle = qtyStyle(wb);
            CellStyle totalLabelStyle = bandLabelStyle(wb, OrderProductSummaryCatalog.Band.TOTAL, true);
            CellStyle totalQtyStyle = bandQtyStyle(wb, OrderProductSummaryCatalog.Band.TOTAL, true);
            Map<OrderProductSummaryCatalog.Band, CellStyle> labelStyles = new EnumMap<>(OrderProductSummaryCatalog.Band.class);
            Map<OrderProductSummaryCatalog.Band, CellStyle> qtyStyles = new EnumMap<>(OrderProductSummaryCatalog.Band.class);
            Map<OrderProductSummaryCatalog.Band, CellStyle> nanjiangStyles = new EnumMap<>(OrderProductSummaryCatalog.Band.class);
            for (OrderProductSummaryCatalog.Band band : OrderProductSummaryCatalog.Band.values()) {
                labelStyles.put(band, bandLabelStyle(wb, band, false));
                qtyStyles.put(band, bandQtyStyle(wb, band, false));
                nanjiangStyles.put(band, nanjiangLabelStyle(wb, band));
            }

            int r = 0;
            Row title = sheet.createRow(r++);
            title.setHeightInPoints(22);
            for (int c = 0; c < 4; c++) {
                Cell cell = title.createCell(c);
                cell.setCellStyle(titleStyle);
            }
            title.getCell(1).setCellValue(sheetData.title());
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 1, 3));

            Row period = sheet.createRow(r++);
            period.setHeightInPoints(18);
            for (int c = 0; c < 4; c++) {
                Cell cell = period.createCell(c);
                cell.setCellStyle(periodStyle);
            }
            period.getCell(1).setCellValue(sheetData.periodLabel());
            sheet.addMergedRegion(new CellRangeAddress(1, 1, 1, 3));

            Row header = sheet.createRow(r++);
            header.setHeightInPoints(18);
            for (int c = 0; c < 4; c++) {
                Cell cell = header.createCell(c);
                cell.setCellStyle(headerStyle);
                cell.setCellValue(HEADERS[c]);
            }

            Row sub = sheet.createRow(r++);
            sub.setHeightInPoints(16);
            for (int c = 0; c < 4; c++) {
                Cell cell = sub.createCell(c);
                cell.setCellStyle(subHeaderStyle);
            }
            sub.getCell(2).setCellValue(sheetData.periodSubLabel() == null ? "" : sheetData.periodSubLabel());

            for (OrderProductSummarySheet.Row rowData : sheetData.rows()) {
                Row row = sheet.createRow(r++);
                row.setHeightInPoints(18);
                Cell name = row.createCell(0);
                boolean nj = rowData.nanjiangHighlight();
                name.setCellStyle(nj
                        ? nanjiangStyles.get(rowData.band())
                        : labelStyles.get(rowData.band()));
                name.setCellValue(rowData.displayName());
                writeQty(row, 1, rowData.qty().systemQty(), qtyStyles.get(rowData.band()));
                writeQty(row, 2, rowData.qty().a4Qty(), qtyStyles.get(rowData.band()));
                writeQty(row, 3, rowData.qty().ticketQty(), qtyStyles.get(rowData.band()));
            }

            Row total = sheet.createRow(r);
            total.setHeightInPoints(20);
            Cell totalLabel = total.createCell(0);
            totalLabel.setCellStyle(totalLabelStyle);
            totalLabel.setCellValue("总件数");
            writeQty(total, 1, sheetData.grandTotal().systemQty(), totalQtyStyle);
            writeQty(total, 2, sheetData.grandTotal().a4Qty(), totalQtyStyle);
            writeQty(total, 3, sheetData.grandTotal().ticketQty(), totalQtyStyle);

            // silence unused
            if (qtyStyle != null) {
                // keep base style factory available for future tweaks
            }

            wb.write(out);
            return out.toByteArray();
        }
    }

    private static void writeQty(Row row, int col, java.math.BigDecimal qty, CellStyle style) {
        Cell cell = row.createCell(col);
        cell.setCellStyle(style);
        String text = OrderProductSummarySheet.formatQty(qty);
        if (!text.isEmpty()) {
            cell.setCellValue(Double.parseDouble(text));
        }
    }

    private static CellStyle titleStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setFillForegroundColor(rgb(0x5B, 0x9B, 0xD5));
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        XSSFFont font = wb.createFont();
        font.setBold(true);
        font.setFontHeightInPoints((short) 14);
        font.setColor(rgb(0xFF, 0xFF, 0xFF));
        style.setFont(font);
        return style;
    }

    private static CellStyle periodStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        Font font = wb.createFont();
        font.setBold(true);
        font.setFontHeightInPoints((short) 11);
        style.setFont(font);
        return style;
    }

    private static CellStyle headerStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        Font font = wb.createFont();
        font.setBold(true);
        font.setFontHeightInPoints((short) 11);
        style.setFont(font);
        return style;
    }

    private static CellStyle subHeaderStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        Font font = wb.createFont();
        font.setFontHeightInPoints((short) 10);
        style.setFont(font);
        return style;
    }

    private static CellStyle qtyStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        return style;
    }

    private static CellStyle bandLabelStyle(XSSFWorkbook wb, OrderProductSummaryCatalog.Band band, boolean bold) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setFillForegroundColor(toXssf(band.fill));
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.LEFT);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        Font font = wb.createFont();
        font.setBold(bold);
        font.setFontHeightInPoints((short) 11);
        style.setFont(font);
        return style;
    }

    private static CellStyle bandQtyStyle(XSSFWorkbook wb, OrderProductSummaryCatalog.Band band, boolean bold) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setFillForegroundColor(toXssf(band.fill));
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        Font font = wb.createFont();
        font.setBold(bold);
        font.setFontHeightInPoints((short) 11);
        style.setFont(font);
        return style;
    }

    private static CellStyle nanjiangLabelStyle(XSSFWorkbook wb, OrderProductSummaryCatalog.Band band) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setFillForegroundColor(toXssf(band.fill));
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.LEFT);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        XSSFFont font = wb.createFont();
        font.setBold(true);
        font.setFontHeightInPoints((short) 11);
        font.setColor(rgb(0xC0, 0x00, 0x00));
        style.setFont(font);
        return style;
    }

    private static void applyBorder(CellStyle style) {
        style.setBorderTop(BorderStyle.THIN);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);
    }

    private static XSSFColor rgb(int r, int g, int b) {
        return new XSSFColor(new byte[]{(byte) r, (byte) g, (byte) b}, null);
    }

    private static XSSFColor toXssf(Color color) {
        return rgb(color.getRed(), color.getGreen(), color.getBlue());
    }
}
