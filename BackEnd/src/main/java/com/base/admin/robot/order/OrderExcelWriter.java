package com.base.admin.robot.order;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 基于样表模板导出：发货单 Sheet3 / ERP 精品 / ERP 冷鲜顺丰，保留样式与合并单元格。
 */
@Component
public class OrderExcelWriter {

    private static final String SHIP_TPL = "order-templates/ship-sheet3.xlsx";
    private static final String ERP_BOUTIQUE_TPL = "order-templates/erp-boutique.xls";
    private static final String ERP_COLD_TPL = "order-templates/erp-cold-sf.xls";
    private static final String DEFAULT_SENDER_MOBILE = "4000005181";
    private static final Pattern GLUED_MOBILE = Pattern.compile("(?:1\\d{10}|400\\d{7})");

    public byte[] writeShipSheet(OrderBatch batch) throws Exception {
        try (InputStream in = new ClassPathResource(SHIP_TPL).getInputStream();
             XSSFWorkbook wb = new XSSFWorkbook(in);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            int sheet1 = wb.getSheetIndex("Sheet1");
            if (sheet1 >= 0) {
                wb.removeSheetAt(sheet1);
            }
            Sheet sheet = wb.getSheet("Sheet3");
            if (sheet == null) {
                sheet = wb.getSheetAt(0);
            }

            CellStyle[] dataStyles = captureRowStyles(sheet.getRow(2), 11);
            CellStyle[] footerStyles = captureRowStyles(sheet.getRow(23), 11);
            CellStyle[] payStyles = captureRowStyles(sheet.getRow(24), 11);
            short dataHeight = sheet.getRow(2) != null ? sheet.getRow(2).getHeight() : 300;
            short footerHeight = sheet.getRow(23) != null ? sheet.getRow(23).getHeight() : 600;
            short payHeight = sheet.getRow(24) != null ? sheet.getRow(24).getHeight() : 900;

            clearSheetBelowHeader(sheet);

            Row title = sheet.getRow(0);
            if (title != null && title.getCell(0) != null) {
                String titleText = shipTitle(batch);
                if (StringUtils.hasText(titleText)) {
                    title.getCell(0).setCellValue(titleText);
                }
            }

            List<OrderLine> lines = batch.getLines();
            List<List<OrderLine>> groups = groupSameShipment(lines);
            int firstDataRow = 2; // 0-based → Excel R3
            int r = firstDataRow;
            int displaySeq = 1;

            for (List<OrderLine> group : groups) {
                int groupStart = r;
                OrderLine head = group.get(0);
                String senderName = personName(stripGluedMobile(head.getSenderName()));
                String senderMobile = firstNonBlank(mobileIn(head.getSenderMobile()),
                        mobileIn(head.getSenderName()), DEFAULT_SENDER_MOBILE);
                String receiverName = head.getReceiverName();
                String receiverMobile = head.getReceiverMobile();
                String address = StringUtils.hasText(head.getFullAddress())
                        ? head.getFullAddress() : head.getRawAddress();
                for (int i = 0; i < group.size(); i++) {
                    OrderLine line = group.get(i);
                    Row row = sheet.createRow(r);
                    row.setHeight(dataHeight);
                    for (int c = 0; c < 11; c++) {
                        Cell cell = row.createCell(c);
                        if (dataStyles[c] != null) {
                            cell.setCellStyle(dataStyles[c]);
                        }
                    }
                    if (i == 0) {
                        row.getCell(0).setCellValue(displaySeq);
                        setString(row.getCell(1), senderName);
                        setString(row.getCell(2), senderMobile);
                        setString(row.getCell(3), receiverName);
                        setString(row.getCell(4), receiverMobile);
                        setString(row.getCell(5), address);
                    }
                    setString(row.getCell(6), line.getProductName());
                    if (line.getQuantity() != null) {
                        row.getCell(7).setCellValue(line.getQuantity().doubleValue());
                    }
                    BigDecimal price = line.getUnitPrice();
                    if (price == null && line.getAmount() != null && line.getQuantity() != null
                            && line.getQuantity().compareTo(BigDecimal.ZERO) > 0) {
                        price = line.getAmount().divide(line.getQuantity(), 2, RoundingMode.HALF_UP);
                    }
                    if (price != null) {
                        row.getCell(8).setCellValue(price.doubleValue());
                    } else {
                        row.getCell(8).setCellValue(0);
                    }
                    int excelRow = r + 1;
                    row.getCell(9).setCellFormula("H" + excelRow + "*I" + excelRow);
                    setString(row.getCell(10), line.getRemark());
                    r++;
                }
                if (r - 1 > groupStart) {
                    for (int c = 0; c <= 5; c++) {
                        sheet.addMergedRegion(new CellRangeAddress(groupStart, r - 1, c, c));
                        Cell top = sheet.getRow(groupStart).getCell(c);
                        if (top != null && top.getCellStyle() != null) {
                            CellStyle centered = wb.createCellStyle();
                            centered.cloneStyleFrom(top.getCellStyle());
                            centered.setVerticalAlignment(VerticalAlignment.CENTER);
                            top.setCellStyle(centered);
                        }
                    }
                }
                displaySeq++;
            }

            int lastDataExcelRow = Math.max(firstDataRow, r - 1) + 1;
            int firstDataExcelRow = firstDataRow + 1;
            if (lines.isEmpty()) {
                lastDataExcelRow = firstDataExcelRow;
            }

            Row sum = sheet.createRow(r);
            sum.setHeight(footerHeight);
            for (int c = 0; c < 11; c++) {
                Cell cell = sum.createCell(c);
                if (footerStyles[c] != null) {
                    cell.setCellStyle(footerStyles[c]);
                }
            }
            setString(sum.getCell(0), "备注");
            setString(sum.getCell(1), buildShipRemark(batch));
            setString(sum.getCell(6), "合计");
            if (!lines.isEmpty()) {
                sum.getCell(7).setCellFormula("SUM(H" + firstDataExcelRow + ":H" + lastDataExcelRow + ")");
                sum.getCell(9).setCellFormula("SUM(J" + firstDataExcelRow + ":J" + lastDataExcelRow + ")");
            } else {
                sum.getCell(7).setCellValue(0);
                sum.getCell(9).setCellValue(0);
            }
            sheet.addMergedRegion(new CellRangeAddress(r, r, 1, 5));

            Row pay = sheet.createRow(r + 1);
            pay.setHeight(payHeight);
            for (int c = 0; c < 11; c++) {
                Cell cell = pay.createCell(c);
                if (payStyles[c] != null) {
                    cell.setCellStyle(payStyles[c]);
                }
            }
            StringBuilder foot = new StringBuilder();
            foot.append("付款时间：").append(nullToEmpty(batch.getPayTime()));
            foot.append("\n积分：").append(nullToEmpty(batch.getMemberName()));
            if (StringUtils.hasText(batch.getMemberName()) && StringUtils.hasText(batch.getMemberMobile())) {
                foot.append(' ');
            }
            foot.append(nullToEmpty(batch.getMemberMobile()));
            if (StringUtils.hasText(batch.getSalesperson())) {
                foot.append("\n营业员：").append(batch.getSalesperson());
            }
            setString(pay.getCell(0), foot.toString());
            sheet.addMergedRegion(new CellRangeAddress(r + 1, r + 1, 0, 10));

            wb.setForceFormulaRecalculation(true);
            wb.write(out);
            return out.toByteArray();
        }
    }

    public byte[] writeBoutiqueErp(OrderBatch batch, List<OrderLine> lines) throws Exception {
        return writeErpFromTemplate(ERP_BOUTIQUE_TPL, batch, lines, OrderTradeNoService.BOUTIQUE_PREFIX);
    }

    public byte[] writeColdSfErp(OrderBatch batch, List<OrderLine> lines) throws Exception {
        return writeErpFromTemplate(ERP_COLD_TPL, batch, lines, OrderTradeNoService.COLD_PREFIX);
    }

    private byte[] writeErpFromTemplate(String classpath, OrderBatch batch, List<OrderLine> lines, String prefix)
            throws Exception {
        try (InputStream in = new ClassPathResource(classpath).getInputStream();
             Workbook wb = new HSSFWorkbook(in);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.getSheet("导入模板");
            if (sheet == null) {
                sheet = wb.getSheetAt(0);
            }
            Row proto = sheet.getRow(1);
            CellStyle[] styles = captureRowStyles(proto, 26);
            short height = proto != null ? proto.getHeight() : 300;
            int lastCol = lastHeadedColumn(sheet.getRow(0));

            for (int r = sheet.getLastRowNum(); r >= 1; r--) {
                Row row = sheet.getRow(r);
                if (row != null) {
                    sheet.removeRow(row);
                }
            }

            int r = 1;
            int fallbackSeq = 1;
            for (OrderLine line : lines) {
                if (!line.importable()) {
                    continue;
                }
                Row row = sheet.createRow(r++);
                row.setHeight(height);
                for (int c = 0; c <= lastCol; c++) {
                    Cell cell = row.createCell(c);
                    if (c < styles.length && styles[c] != null) {
                        cell.setCellStyle(styles[c]);
                    }
                }
                String tradeNo = StringUtils.hasText(line.getTradeNo())
                        ? line.getTradeNo()
                        : OrderTradeNoService.format(prefix, java.time.LocalDate.now(),
                        OrderTradeNoService.defaultPeriod(java.time.LocalTime.now()), fallbackSeq++);
                setString(row.getCell(0), tradeNo);
                String memberName = nullToEmpty(line.getMemberName()).trim();
                String storedNick = nullToEmpty(line.getBuyerNick()).trim();
                if (!StringUtils.hasText(memberName) && !StringUtils.hasText(storedNick)) {
                    memberName = nullToEmpty(batch.getMemberName()).trim();
                }
                if (!StringUtils.hasText(memberName) && !StringUtils.hasText(storedNick)) {
                    memberName = personName(stripGluedMobile(line.getSenderName()));
                }
                if (!StringUtils.hasText(memberName) && sameMobile(storedNick, line.getSenderMobile())) {
                    memberName = personName(stripGluedMobile(line.getSenderName()));
                }
                String buyerNick = firstNonBlank(line.getSenderMobile(), mobileIn(line.getSenderName()));
                setString(row.getCell(1), memberName);
                setString(row.getCell(2), buyerNick);
                setString(row.getCell(3), line.getReceiverName());
                setString(row.getCell(4), line.getReceiverMobile());
                setString(row.getCell(5), line.getReceiverMobile());
                setString(row.getCell(6), StringUtils.hasText(line.getFullAddress())
                        ? line.getFullAddress() : line.getRawAddress());
                setString(row.getCell(7), firstNonBlank(line.getSenderMobile(), DEFAULT_SENDER_MOBILE));
                setString(row.getCell(8), line.getGoodsCode());
                setString(row.getCell(9), line.getProductName());
                setString(row.getCell(10), "");
                if (line.getQuantity() != null) {
                    row.getCell(11).setCellValue(line.getQuantity().doubleValue());
                }
                BigDecimal price = line.getUnitPrice();
                if (price == null && line.getAmount() != null && line.getQuantity() != null
                        && line.getQuantity().compareTo(BigDecimal.ZERO) > 0) {
                    price = line.getAmount().divide(line.getQuantity(), 2, RoundingMode.HALF_UP);
                }
                if (price != null) {
                    setString(row.getCell(12), price.stripTrailingZeros().toPlainString());
                }
                setString(row.getCell(13), "");
                setString(row.getCell(14), line.getCollectedAt());
                setString(row.getCell(15), "");
                setString(row.getCell(16), "线下支付");
                String sellerMsg = StringUtils.hasText(line.getRemark())
                        ? line.getRemark().trim()
                        : nullToEmpty(batch.getFooterRemark());
                setString(row.getCell(17), sellerMsg);
                setString(row.getCell(18), "");
            }
            stripUnheadedColumns(sheet, lastCol);
            wb.write(out);
            return out.toByteArray();
        }
    }

    /** 最后一个有表头的列。没有表头的末列不进入导入文件。 */
    private static int lastHeadedColumn(Row header) {
        if (header == null) {
            return 24;
        }
        int last = -1;
        short n = header.getLastCellNum();
        for (int c = 0; c < n; c++) {
            Cell cell = header.getCell(c);
            String v = cell == null ? "" : cell.toString().trim();
            if (StringUtils.hasText(v)) {
                last = c;
            }
        }
        return last < 0 ? 24 : last;
    }

    private static void stripUnheadedColumns(Sheet sheet, int lastCol) {
        for (int r = 0; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            short n = row.getLastCellNum();
            for (int c = n - 1; c > lastCol; c--) {
                Cell cell = row.getCell(c);
                if (cell != null) {
                    row.removeCell(cell);
                }
            }
        }
    }

    private static void clearSheetBelowHeader(Sheet sheet) {
        List<CellRangeAddress> keep = new ArrayList<>();
        for (int i = sheet.getNumMergedRegions() - 1; i >= 0; i--) {
            CellRangeAddress region = sheet.getMergedRegion(i);
            if (region.getFirstRow() == 0 && region.getLastRow() == 0
                    && region.getFirstColumn() == 0 && region.getLastColumn() >= 10) {
                keep.add(region);
            }
            sheet.removeMergedRegion(i);
        }
        for (int r = sheet.getLastRowNum(); r >= 2; r--) {
            Row row = sheet.getRow(r);
            if (row != null) {
                sheet.removeRow(row);
            }
        }
        for (CellRangeAddress region : keep) {
            sheet.addMergedRegion(region);
        }
    }

    private static CellStyle[] captureRowStyles(Row row, int cols) {
        CellStyle[] styles = new CellStyle[cols];
        if (row == null) {
            return styles;
        }
        for (int c = 0; c < cols; c++) {
            Cell cell = row.getCell(c);
            if (cell != null) {
                styles[c] = cell.getCellStyle();
            }
        }
        return styles;
    }

    /**
     * 表头沿用原发货单标题。营业员是人名时才写成「发货单-姓名」。
     * 发件人、400 电话拼出来的标题不用。
     */
    private static String shipTitle(OrderBatch batch) {
        String fromSheet = batch.getSheetTitle() == null ? "" : batch.getSheetTitle().trim();
        if (isCustomerSheetTitle(fromSheet)) {
            return fromSheet.startsWith("发货单") ? fromSheet : "发货单-" + fromSheet;
        }
        String rawSales = batch.getSalesperson() == null ? "" : batch.getSalesperson().trim();
        String sales = stripGluedMobile(rawSales);
        if (StringUtils.hasText(sales) && !GLUED_MOBILE.matcher(rawSales).find()) {
            return "发货单-" + sales;
        }
        return "";
    }

    private static boolean isCustomerSheetTitle(String title) {
        return StringUtils.hasText(title)
                && title.contains("发货单")
                && !GLUED_MOBILE.matcher(title).find();
    }

    /** 同一发件人、收件人、电话、地址的多行产品合成一单。 */
    private static List<List<OrderLine>> groupSameShipment(List<OrderLine> lines) {
        List<List<OrderLine>> groups = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        if (lines == null) {
            return groups;
        }
        for (OrderLine line : lines) {
            if (line == null) {
                continue;
            }
            String key = shipmentKey(line);
            int found = keys.indexOf(key);
            if (found >= 0) {
                groups.get(found).add(line);
            } else {
                List<OrderLine> group = new ArrayList<>();
                group.add(line);
                groups.add(group);
                keys.add(key);
            }
        }
        return groups;
    }

    private static String shipmentKey(OrderLine line) {
        String address = StringUtils.hasText(line.getFullAddress()) ? line.getFullAddress() : line.getRawAddress();
        return stripGluedMobile(line.getSenderName()) + "|"
                + nullToEmpty(line.getReceiverName()).trim() + "|"
                + digits(line.getReceiverMobile()) + "|"
                + OrderAddressEngine.normalize(address);
    }

    private static String personName(String name) {
        if (!StringUtils.hasText(name)) {
            return "";
        }
        String text = name.trim();
        int cut = text.length();
        for (String mark : new String[]{"积分到", "会员", "发货人", "发件人", "寄件人", "收货人", "收件人"}) {
            int index = text.indexOf(mark);
            if (index >= 0 && index < cut) {
                cut = index;
            }
        }
        return text.substring(0, cut).replaceAll("\\s+", " ").trim();
    }

    private static String stripGluedMobile(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        return GLUED_MOBILE.matcher(text).replaceAll("").trim();
    }

    private static String mobileIn(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        java.util.regex.Matcher matcher = GLUED_MOBILE.matcher(text);
        return matcher.find() ? matcher.group() : "";
    }

    private static boolean sameMobile(String left, String right) {
        String a = digits(left);
        String b = digits(right);
        return StringUtils.hasText(a) && a.equals(b);
    }

    private static String digits(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        return text.replaceAll("\\D", "");
    }

    private static String buildShipRemark(OrderBatch batch) {
        if (StringUtils.hasText(batch.getFooterRemark())) {
            return batch.getFooterRemark();
        }
        StringBuilder sb = new StringBuilder();
        int block = batch.blockedCount();
        if (block > 0) {
            sb.append("有 ").append(block).append(" 行地址待补，已在备注标出。");
        }
        return sb.toString();
    }

    private static void setString(Cell cell, String value) {
        if (cell == null) {
            return;
        }
        cell.setCellValue(value == null ? "" : value);
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) {
            return "";
        }
        for (String v : vals) {
            if (StringUtils.hasText(v)) {
                return v;
            }
        }
        return "";
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** 兼容旧调用：若无模板则退回空实现不再使用。 */
    @Deprecated
    public byte[] writeReviewSheet(OrderBatch batch) {
        return new byte[0];
    }

    @Deprecated
    public byte[] writeErpSheet(OrderBatch batch, String tradeNoPrefix) throws Exception {
        List<OrderLine> lines = batch.getLines().stream().filter(OrderLine::importable).toList();
        return writeBoutiqueErp(batch, lines);
    }
}
