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
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 读取 ERP-精品门店订单导入表 / ERP-冷鲜顺丰导入表，还原为待写入企得宝的订单行。
 */
@Component
public class OrderErpSheetParser {

    private final DataFormatter formatter = new DataFormatter();

    public record ParsedErp(OrderBatch batch, int boutiqueRows, int coldRows) {
    }

    public ParsedErp parse(byte[] boutique, byte[] cold) throws Exception {
        OrderBatch batch = new OrderBatch();
        int boutiqueRows = 0;
        int coldRows = 0;
        if (boutique != null && boutique.length > 0) {
            boutiqueRows = readSheet(boutique, batch, false);
        }
        if (cold != null && cold.length > 0) {
            coldRows = readSheet(cold, batch, true);
        }
        int seq = 1;
        for (OrderLine line : batch.getLines()) {
            line.setSeq(seq++);
        }
        return new ParsedErp(batch, boutiqueRows, coldRows);
    }

    private int readSheet(byte[] bytes, OrderBatch batch, boolean cold) throws Exception {
        int count = 0;
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            Sheet sheet = wb.getSheet("导入模板");
            if (sheet == null) {
                sheet = wb.getSheetAt(0);
            }
            for (int r = 1; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                String receiver = text(row.getCell(3));
                String product = text(row.getCell(9));
                String tradeNo = text(row.getCell(0));
                if (!StringUtils.hasText(receiver) && !StringUtils.hasText(product) && !StringUtils.hasText(tradeNo)) {
                    continue;
                }
                OrderLine line = new OrderLine();
                line.setTradeNo(tradeNo);
                line.setColdFresh(cold);
                line.setMemberName(text(row.getCell(1)));
                line.setSenderName(text(row.getCell(1)));
                line.setBuyerNick(text(row.getCell(2)));
                line.setReceiverName(receiver);
                line.setReceiverPhone(text(row.getCell(4)));
                line.setReceiverMobile(first(text(row.getCell(5)), text(row.getCell(4))));
                line.setSenderMobile(text(row.getCell(7)));
                String address = text(row.getCell(6));
                line.setRawAddress(address);
                line.setFullAddress(address);
                line.setGoodsCode(text(row.getCell(8)));
                line.setProductName(product);
                line.setGoodsSpec(text(row.getCell(10)));
                line.setQuantity(decimal(row.getCell(11), BigDecimal.ONE));
                line.setUnitPrice(decimal(row.getCell(12), null));
                line.setFreight(decimal(row.getCell(13), null));
                line.setPayTime(text(row.getCell(14)));
                line.setAmount(decimal(row.getCell(15), null));
                line.setPayMethod(text(row.getCell(16)));
                line.setRemark(text(row.getCell(17)));
                line.setSystemRemark(text(row.getCell(18)));
                line.setInvoiceType(text(row.getCell(19)));
                line.setInvoiceKind(text(row.getCell(20)));
                line.setInvoiceTitleType(text(row.getCell(21)));
                line.setInvoiceTitle(text(row.getCell(22)));
                line.setTaxpayerNumber(text(row.getCell(23)));
                line.setInvoiceAmount(decimal(row.getCell(24), null));
                line.setSalesperson(text(row.getCell(25)));
                line.setAddressStatus(OrderAddressStatus.OK);
                if (!StringUtils.hasText(batch.getMemberName()) && StringUtils.hasText(line.getMemberName())) {
                    batch.setMemberName(line.getMemberName());
                }
                if (!StringUtils.hasText(batch.getMemberMobile()) && StringUtils.hasText(line.getBuyerNick())) {
                    batch.setMemberMobile(line.getBuyerNick());
                }
                if (!StringUtils.hasText(batch.getPayTime()) && StringUtils.hasText(line.getPayTime())) {
                    batch.setPayTime(line.getPayTime());
                }
                if (!StringUtils.hasText(batch.getSalesperson()) && StringUtils.hasText(line.getSalesperson())) {
                    batch.setSalesperson(line.getSalesperson());
                }
                batch.getLines().add(line);
                count++;
            }
        }
        return count;
    }

    private String text(Cell cell) {
        if (cell == null) {
            return "";
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            double v = cell.getNumericCellValue();
            if (v == Math.rint(v) && Math.abs(v) < 1_000_000_000_000d) {
                return BigDecimal.valueOf(v).toBigInteger().toString();
            }
        }
        String v = formatter.formatCellValue(cell);
        return v == null ? "" : v.trim();
    }

    private BigDecimal decimal(Cell cell, BigDecimal fallback) {
        String raw = text(cell);
        if (!StringUtils.hasText(raw)) {
            return fallback;
        }
        try {
            return new BigDecimal(raw.replace(",", ""));
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static String first(String a, String b) {
        return StringUtils.hasText(a) ? a : (b == null ? "" : b);
    }

    public List<OrderLine> linesOf(ParsedErp parsed) {
        return parsed == null ? List.of() : new ArrayList<>(parsed.batch().getLines());
    }
}
