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

import java.io.ByteArrayOutputStream;

/**
 * 订单快照 Excel（同收货人合并）。
 */
@Component
public class OrderSnapshotExcelWriter {

    private static final String[] HEADERS = {
            "序号",
            "收货人姓名\n（要全名）",
            "收货手机号\n前三位+后四位",
            "收货地址（简略版）\n省+市+单元门号",
            "货品*数量"
    };

    public byte[] write(OrderSnapshotSheet sheetData) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("订单快照");
            sheet.setColumnWidth(0, 8 * 256);
            sheet.setColumnWidth(1, 14 * 256);
            sheet.setColumnWidth(2, 18 * 256);
            sheet.setColumnWidth(3, 36 * 256);
            sheet.setColumnWidth(4, 28 * 256);

            CellStyle titleStyle = titleStyle(wb);
            CellStyle headerStyle = headerStyle(wb);
            CellStyle dataStyle = dataStyle(wb);
            CellStyle centerStyle = centerStyle(wb);
            CellStyle totalStyle = totalStyle(wb);

            int r = 0;
            Row title = sheet.createRow(r++);
            title.setHeightInPoints(22);
            for (int c = 0; c < 5; c++) {
                Cell cell = title.createCell(c);
                cell.setCellStyle(titleStyle);
            }
            title.getCell(0).setCellValue(sheetData.title()
                    + (sheetData.periodLabel().isEmpty() ? "" : " " + sheetData.periodLabel()));
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, 4));

            Row header = sheet.createRow(r++);
            header.setHeightInPoints(36);
            for (int c = 0; c < 5; c++) {
                Cell cell = header.createCell(c);
                cell.setCellStyle(headerStyle);
                cell.setCellValue(HEADERS[c]);
            }

            for (OrderSnapshotSheet.Row rowData : sheetData.rows()) {
                Row row = sheet.createRow(r++);
                row.setHeightInPoints(20);
                Cell seq = row.createCell(0);
                seq.setCellStyle(centerStyle);
                seq.setCellValue(rowData.seq());
                writeText(row, 1, rowData.receiverName(), dataStyle);
                writeText(row, 2, rowData.maskedMobile(), centerStyle);
                writeText(row, 3, rowData.briefAddress(), dataStyle);
                writeText(row, 4, rowData.goodsText(), dataStyle);
            }

            // 留白几行贴近样表
            for (int i = 0; i < 3; i++) {
                Row blank = sheet.createRow(r++);
                blank.setHeightInPoints(18);
                for (int c = 0; c < 5; c++) {
                    Cell cell = blank.createCell(c);
                    cell.setCellStyle(dataStyle);
                }
            }

            Row total = sheet.createRow(r);
            total.setHeightInPoints(22);
            for (int c = 0; c < 5; c++) {
                Cell cell = total.createCell(c);
                cell.setCellStyle(totalStyle);
            }
            total.getCell(0).setCellValue("合计");
            total.getCell(1).setCellValue("一共" + sheetData.totalOrders() + "订单");
            total.getCell(4).setCellValue("一共" + OrderSnapshotSheet.formatQty(sheetData.totalPieces()) + "件货品");

            wb.write(out);
            return out.toByteArray();
        }
    }

    private static void writeText(Row row, int col, String text, CellStyle style) {
        Cell cell = row.createCell(col);
        cell.setCellStyle(style);
        cell.setCellValue(text == null ? "" : text);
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

    private static CellStyle headerStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setFillForegroundColor(rgb(0xD9, 0xE2, 0xF3));
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setWrapText(true);
        Font font = wb.createFont();
        font.setBold(true);
        font.setFontHeightInPoints((short) 10);
        style.setFont(font);
        return style;
    }

    private static CellStyle dataStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setAlignment(HorizontalAlignment.LEFT);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setWrapText(true);
        return style;
    }

    private static CellStyle centerStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        return style;
    }

    private static CellStyle totalStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        applyBorder(style);
        style.setFillForegroundColor(rgb(0xF8, 0xCB, 0xAD));
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        Font font = wb.createFont();
        font.setBold(true);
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
}
