package com.base.admin.robot.order;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/**
 * 解析销售确认用发货单（模板 2 / 样例 3、4 的 Sheet1）。
 */
@Component
public class OrderShipSheetParser {

    private final DataFormatter formatter = new DataFormatter();

    public OrderBatch parse(byte[] bytes) throws Exception {
        try (InputStream in = new ByteArrayInputStream(bytes);
             Workbook wb = WorkbookFactory.create(in)) {
            Sheet sheet = wb.getNumberOfSheets() > 0 ? wb.getSheetAt(0) : null;
            if (sheet == null) {
                return new OrderBatch();
            }
            return parseSheet(sheet);
        }
    }

    private OrderBatch parseSheet(Sheet sheet) {
        OrderBatch batch = new OrderBatch();
        Row header = null;
        int headerRowIdx = -1;
        for (int i = 0; i <= Math.min(5, sheet.getLastRowNum()); i++) {
            Row row = sheet.getRow(i);
            if (row == null) {
                continue;
            }
            String joined = rowText(row);
            if (joined.contains("收件人") && joined.contains("邮寄地址") && joined.contains("产品")) {
                header = row;
                headerRowIdx = i;
                break;
            }
        }
        if (header == null) {
            return batch;
        }
        batch.setSheetTitle(readSheetTitle(sheet, headerRowIdx));
        Map<String, Integer> col = mapHeader(header);
        OrderLine last = null;
        for (int r = headerRowIdx + 1; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            String a0 = cell(row, 0);
            if (a0.startsWith("备注") || a0.startsWith("付款") || a0.contains("合计")) {
                if (a0.startsWith("备注") && StringUtils.hasText(cell(row, 1))) {
                    batch.setFooterRemark(cell(row, 1));
                }
                if (a0.startsWith("付款") || a0.contains("积分")) {
                    parseFooter(batch, a0 + " " + cell(row, 1));
                }
                continue;
            }
            String receiver = cell(row, col.getOrDefault("收件人", 3));
            String address = cell(row, col.getOrDefault("邮寄地址", 5));
            String product = cell(row, col.getOrDefault("产品名称", 6));
            if (!StringUtils.hasText(receiver) && !StringUtils.hasText(address) && !StringUtils.hasText(product)) {
                continue;
            }
            OrderLine line = new OrderLine();
            String seqText = cell(row, col.getOrDefault("序号", 0));
            if (StringUtils.hasText(seqText)) {
                try {
                    line.setSeq(new BigDecimal(seqText.replaceAll("[^0-9.]", "")).intValue());
                } catch (Exception ex) {
                    line.setSeq(batch.getLines().size() + 1);
                }
            } else if (last != null) {
                line.setSeq(last.getSeq());
                if (!StringUtils.hasText(receiver)) {
                    receiver = last.getReceiverName();
                }
                if (!StringUtils.hasText(address)) {
                    address = last.getRawAddress();
                }
                if (!StringUtils.hasText(cell(row, col.getOrDefault("电话", 4)))
                        && col.containsKey("电话")) {
                    // keep last mobile via fill below
                }
            } else {
                line.setSeq(batch.getLines().size() + 1);
            }
            line.setSenderName(nz(cell(row, col.getOrDefault("发件人", 1)), last == null ? "" : last.getSenderName()));
            // 模板：B发件人 C电话(发) D收件人 E电话(收)
            line.setSenderMobile(nz(cell(row, 2), last == null ? "" : last.getSenderMobile()));
            line.setReceiverName(nz(receiver, last == null ? "" : last.getReceiverName()));
            line.setReceiverMobile(nz(cell(row, 4), last == null ? "" : last.getReceiverMobile()));
            line.setRawAddress(nz(address, last == null ? "" : last.getRawAddress()));
            line.setProductName(product);
            line.setOriginalProductName(product);
            line.setSheetIndex(0);
            line.setSheetRow(r);
            line.setHeaderRow(headerRowIdx);
            line.setAddressCol(columnOf(col, "地址", 5));
            line.setProductCol(columnOf(col, "产品", 6));
            String qtyCell = cell(row, col.getOrDefault("数量", 7));
            line.setQuantity(parseDecimal(qtyCell, BigDecimal.ONE));
            line.setQuantityStated(StringUtils.hasText(qtyCell));
            Integer priceCol = col.get("单价");
            Integer amountCol = col.get("金额");
            if (priceCol != null) {
                line.setUnitPrice(parseDecimal(cell(row, priceCol), null));
            }
            if (amountCol != null) {
                line.setAmount(parseDecimal(cell(row, amountCol), null));
            } else if (col.containsKey("金额") == false && col.getOrDefault("数量", 7) == 7) {
                // 简单模板无单价：I=金额
                line.setAmount(parseDecimal(cell(row, 8), null));
            }
            Integer remarkCol = col.getOrDefault("备注", col.containsKey("单价") ? 10 : 9);
            line.setRemark(cell(row, remarkCol));
            if (!StringUtils.hasText(line.getProductName())) {
                continue;
            }
            batch.getLines().add(line);
            last = line;
        }
        // 再扫页脚
        for (int r = headerRowIdx + 1; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            String t = rowText(row);
            if (t.contains("付款时间") || t.contains("积分")) {
                parseFooter(batch, t);
            }
        }
        return batch;
    }

    private void parseFooter(OrderBatch batch, String text) {
        if (!StringUtils.hasText(text)) {
            return;
        }
        MatcherPay.extract(batch, text);
    }

    private static final class MatcherPay {
        static void extract(OrderBatch batch, String text) {
            int payIdx = text.indexOf("付款时间");
            if (payIdx >= 0) {
                String rest = text.substring(payIdx + 4).replace("：", ":").trim();
                if (rest.startsWith(":")) {
                    rest = rest.substring(1).trim();
                }
                int cut = indexOfAny(rest, "积分", "新办", "\n");
                batch.setPayTime((cut > 0 ? rest.substring(0, cut) : rest).trim());
            }
            int mIdx = Math.max(text.indexOf("积分："), text.indexOf("积分:"));
            if (mIdx < 0) {
                mIdx = text.indexOf("积分到");
            }
            if (mIdx >= 0) {
                String rest = text.substring(mIdx).replace("积分：", "").replace("积分:", "")
                        .replace("积分到", "").trim();
                if (rest.startsWith("：") || rest.startsWith(":")) {
                    rest = rest.substring(1).trim();
                }
                String[] nm = OrderAddressEngine.splitNameMobile(rest.split("\\s+")[0]);
                if (StringUtils.hasText(nm[1])) {
                    batch.setMemberMobile(nm[1]);
                    batch.setMemberName(nm[0]);
                } else {
                    batch.setMemberMobile(rest);
                }
            }
        }

        static int indexOfAny(String s, String... keys) {
            int best = -1;
            for (String k : keys) {
                int i = s.indexOf(k);
                if (i >= 0 && (best < 0 || i < best)) {
                    best = i;
                }
            }
            return best;
        }
    }

    private Map<String, Integer> mapHeader(Row header) {
        Map<String, Integer> map = new HashMap<>();
        for (Cell cell : header) {
            String v = formatter.formatCellValue(cell).trim();
            if (!StringUtils.hasText(v)) {
                continue;
            }
            map.put(v, cell.getColumnIndex());
        }
        return map;
    }

    private String cell(Row row, int idx) {
        if (row == null || idx < 0) {
            return "";
        }
        Cell cell = row.getCell(idx);
        if (cell == null) {
            return "";
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            return formatter.formatCellValue(cell).trim();
        }
        return formatter.formatCellValue(cell).trim();
    }

    private String rowText(Row row) {
        StringBuilder sb = new StringBuilder();
        for (Cell cell : row) {
            sb.append(formatter.formatCellValue(cell)).append(' ');
        }
        return sb.toString();
    }

    private String readSheetTitle(Sheet sheet, int headerRowIdx) {
        for (int i = 0; i < headerRowIdx; i++) {
            Row row = sheet.getRow(i);
            if (row == null) {
                continue;
            }
            String text = rowText(row).replace(" ", "");
            int at = text.indexOf("发货单");
            if (at >= 0) {
                String title = text.substring(at).trim();
                int cut = title.indexOf("序号");
                if (cut > 0) {
                    title = title.substring(0, cut).trim();
                }
                return title;
            }
        }
        return "";
    }

    private static int columnOf(Map<String, Integer> col, String keyword, int fallback) {
        for (Map.Entry<String, Integer> entry : col.entrySet()) {
            if (entry.getKey() != null && entry.getKey().contains(keyword)) {
                return entry.getValue();
            }
        }
        return fallback;
    }

    private static String nz(String v, String fallback) {
        return StringUtils.hasText(v) ? v : fallback;
    }

    private static BigDecimal parseDecimal(String text, BigDecimal defaultVal) {
        if (!StringUtils.hasText(text)) {
            return defaultVal;
        }
        try {
            return new BigDecimal(text.replace(",", "").trim());
        } catch (Exception ex) {
            return defaultVal;
        }
    }
}
