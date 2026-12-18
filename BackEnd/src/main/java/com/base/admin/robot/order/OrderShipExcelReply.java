package com.base.admin.robot.order;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 发货单单聊收到 Excel 后，把补全的产品和地址写回原表：改过的行标黄，并增加「信息备注」。
 */
@Component
public class OrderShipExcelReply {

    private final OrderFileContentParser fileParser;
    private final OrderAddressEngine addressEngine;
    private final OrderGoodsCodeService goodsCodeService;
    private final OrderShipCompletedImageRenderer imageRenderer;
    private final DataFormatter formatter = new DataFormatter();

    public OrderShipExcelReply(OrderFileContentParser fileParser,
                               OrderAddressEngine addressEngine,
                               OrderGoodsCodeService goodsCodeService,
                               OrderShipCompletedImageRenderer imageRenderer) {
        this.fileParser = fileParser;
        this.addressEngine = addressEngine;
        this.goodsCodeService = goodsCodeService;
        this.imageRenderer = imageRenderer;
    }

    public record Completed(byte[] excel, byte[] png, OrderBatch batch, int filledRows, int blockedRows) {
    }

    public Completed complete(byte[] bytes) throws Exception {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        OrderBatch batch = fileParser.parseOrderBatch(bytes);
        if (batch.getLines() == null || batch.getLines().isEmpty()) {
            return null;
        }
        addressEngine.enrichAll(batch);
        try {
            goodsCodeService.enrichForShipCopy(batch);
        } catch (Exception ex) {
            batch.setGoodsLookupNote("商品主数据暂不可用：" + (ex.getMessage() == null ? "" : ex.getMessage()));
        }
        OrderProductSummaryCatalog.applyCollectedName(batch);
        int filled = 0;
        int blocked = 0;
        for (OrderLine line : batch.getLines()) {
            if (line.getAddressStatus() == OrderAddressStatus.BLOCK) {
                blocked++;
            } else if (StringUtils.hasText(remarkOf(line))) {
                filled++;
            }
        }
        return new Completed(writeBack(bytes, batch), imageRenderer.render(batch), batch, filled, blocked);
    }

    /** 地址或产品有补全、或这一行补不全时，写进「信息备注」。没改过的行返回空。 */
    public static String remarkOf(OrderLine line) {
        if (line == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (line.getAddressStatus() == OrderAddressStatus.BLOCK) {
            String note = empty(line.getAddressNote());
            if (note.contains("门牌") || note.contains("过短") || note.contains("较短")) {
                append(sb, "提示：" + note);
            } else {
                append(sb, "地址未补全：" + note);
            }
        } else if (line.getAddressStatus() == OrderAddressStatus.FIXED
                || addressChanged(line)) {
            String note = empty(line.getAddressNote());
            if (StringUtils.hasText(note)) {
                append(sb, "地址：" + note);
            } else if (StringUtils.hasText(line.getFullAddress())) {
                append(sb, "地址补为「" + line.getFullAddress() + "」");
            }
        }
        String original = empty(line.getOriginalProductName()).trim();
        String now = empty(line.getProductName()).trim();
        if (StringUtils.hasText(original) && StringUtils.hasText(now) && !original.equals(now)) {
            append(sb, "产品：「" + original + "」补为「" + now + "」");
        }
        String goods = empty(line.getGoodsMatchNote());
        if (goods.startsWith("未匹配") || goods.startsWith("多候选") || "无品名".equals(goods)) {
            append(sb, "产品：" + goods);
        }
        return sb.toString();
    }

    public byte[] writeBack(byte[] source, OrderBatch batch) throws Exception {
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(source))) {
            Map<String, Integer> noteCols = new HashMap<>();
            Map<Short, CellStyle> yellowByStyle = new HashMap<>();
            for (OrderLine line : batch.getLines()) {
                if (line.getSheetIndex() < 0 || line.getSheetRow() < 0 || line.getSheetIndex() >= wb.getNumberOfSheets()) {
                    continue;
                }
                Sheet sheet = wb.getSheetAt(line.getSheetIndex());
                Row row = sheet.getRow(line.getSheetRow());
                if (row == null) {
                    continue;
                }
                String remark = remarkOf(line);
                int noteCol = noteColumn(sheet, line.getHeaderRow(), noteCols);
                if (line.getAddressCol() >= 0 && StringUtils.hasText(line.getFullAddress())
                        && addressWritable(line)) {
                    cell(row, line.getAddressCol()).setCellValue(line.getFullAddress());
                }
                if (line.getProductCol() >= 0 && StringUtils.hasText(line.getProductName())) {
                    String original = empty(line.getOriginalProductName()).trim();
                    if (!original.equals(line.getProductName().trim())) {
                        cell(row, line.getProductCol()).setCellValue(line.getProductName().trim());
                    }
                }
                if (!StringUtils.hasText(remark)) {
                    continue;
                }
                Cell note = cell(row, noteCol);
                note.setCellValue(remark);
                int last = Math.max(noteCol, row.getLastCellNum() - 1);
                for (int c = 0; c <= last; c++) {
                    Cell target = cell(row, c);
                    target.setCellStyle(yellow(wb, target, yellowByStyle));
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();
        }
    }

    private int noteColumn(Sheet sheet, int headerRowIdx, Map<String, Integer> cache) {
        String key = sheet.getSheetName() + "#" + headerRowIdx;
        Integer cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        Row header = headerRowIdx >= 0 ? sheet.getRow(headerRowIdx) : null;
        int found = -1;
        int last = 0;
        if (header != null) {
            last = Math.max(header.getLastCellNum(), 0);
            for (Cell cell : header) {
                String text = formatter.formatCellValue(cell).replace(" ", "");
                if (text.contains("信息备注")) {
                    found = cell.getColumnIndex();
                    break;
                }
            }
        }
        if (found < 0) {
            found = last;
            Row target = header == null ? sheet.createRow(Math.max(headerRowIdx, 0)) : header;
            target.createCell(found).setCellValue("信息备注");
        }
        cache.put(key, found);
        return found;
    }

    private static Cell cell(Row row, int col) {
        Cell cell = row.getCell(col);
        return cell == null ? row.createCell(col) : cell;
    }

    private static CellStyle yellow(Workbook wb, Cell cell, Map<Short, CellStyle> cache) {
        short key = cell.getCellStyle() == null ? -1 : cell.getCellStyle().getIndex();
        CellStyle cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        CellStyle style = wb.createCellStyle();
        if (cell.getCellStyle() != null) {
            style.cloneStyleFrom(cell.getCellStyle());
        }
        style.setFillForegroundColor(IndexedColors.LIGHT_YELLOW.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setWrapText(true);
        cache.put(key, style);
        return style;
    }

    /** 省市区已经齐的地址写回单元格。缺省、市或区县的行仍留原文。 */
    private static boolean addressWritable(OrderLine line) {
        if (line.getAddressStatus() != OrderAddressStatus.BLOCK) {
            return true;
        }
        return StringUtils.hasText(line.getProvince())
                && StringUtils.hasText(line.getCity())
                && StringUtils.hasText(line.getDistrict());
    }

    private static boolean addressChanged(OrderLine line) {
        String raw = OrderAddressEngine.normalize(line.getRawAddress());
        String full = line.getFullAddress() == null ? "" : OrderAddressEngine.normalize(line.getFullAddress());
        return StringUtils.hasText(full) && !full.equals(raw);
    }

    private static void append(StringBuilder sb, String part) {
        if (!StringUtils.hasText(part)) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append('；');
        }
        sb.append(part);
    }

    private static String empty(String value) {
        return value == null ? "" : value;
    }
}
