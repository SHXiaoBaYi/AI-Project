package com.base.admin.robot.order;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 生成发货单 / 核对表 / ERP 精品导入表（xlsx）。
 */
@Component
public class OrderExcelWriter {

    private static final DateTimeFormatter PAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String[] ERP_HEADERS = {
            "交易单号", "会员名称", "买家昵称", "收件人", "收件人电话", "收件人手机", "收件地址",
            "发件人手机号", "商品编码", "商品名称", "规格名称", "商品数量", "实际售价", "运费",
            "支付时间 (精确到分)", "支付金额", "支付方式", "卖家备注", "系统备注",
            "发票类型", "发票种类", "发票抬头类型", "发票抬头", "纳税人识别号", "发票金额", "销售员"
    };

    public byte[] writeShipSheet(OrderBatch batch) throws Exception {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("发货单");
            Row title = sheet.createRow(0);
            title.createCell(0).setCellValue("发货单-小灵通导单");
            Row header = sheet.createRow(1);
            String[] cols = {"序号", "发件人", "电话", "收件人", "电话", "邮寄地址", "产品名称", "商品编码", "数量", "单价", "金额", "备注", "地址状态"};
            for (int i = 0; i < cols.length; i++) {
                header.createCell(i).setCellValue(cols[i]);
            }
            int r = 2;
            int lastSeq = -1;
            BigDecimal qtySum = BigDecimal.ZERO;
            BigDecimal amtSum = BigDecimal.ZERO;
            for (OrderLine line : batch.getLines()) {
                Row row = sheet.createRow(r++);
                boolean showSeq = line.getSeq() != lastSeq;
                lastSeq = line.getSeq();
                if (showSeq) {
                    row.createCell(0).setCellValue(line.getSeq());
                }
                row.createCell(1).setCellValue(line.getSenderName());
                row.createCell(2).setCellValue(line.getSenderMobile());
                row.createCell(3).setCellValue(line.getReceiverName());
                row.createCell(4).setCellValue(line.getReceiverMobile());
                row.createCell(5).setCellValue(StringUtils.hasText(line.getFullAddress())
                        ? line.getFullAddress() : line.getRawAddress());
                row.createCell(6).setCellValue(line.getProductName());
                row.createCell(7).setCellValue(line.getGoodsCode());
                if (line.getQuantity() != null) {
                    row.createCell(8).setCellValue(line.getQuantity().doubleValue());
                    qtySum = qtySum.add(line.getQuantity());
                }
                if (line.getUnitPrice() != null) {
                    row.createCell(9).setCellValue(line.getUnitPrice().doubleValue());
                }
                BigDecimal amt = line.getAmount();
                if (amt == null && line.getUnitPrice() != null && line.getQuantity() != null) {
                    amt = line.getUnitPrice().multiply(line.getQuantity());
                }
                if (amt != null) {
                    row.createCell(10).setCellValue(amt.doubleValue());
                    amtSum = amtSum.add(amt);
                }
                String remark = line.getRemark();
                if (StringUtils.hasText(line.getGoodsMatchNote())) {
                    remark = (StringUtils.hasText(remark) ? remark + "；" : "") + line.getGoodsMatchNote();
                }
                row.createCell(11).setCellValue(remark);
                row.createCell(12).setCellValue(line.getAddressStatus().name()
                        + (StringUtils.hasText(line.getAddressNote()) ? (" " + line.getAddressNote()) : ""));
            }
            Row sum = sheet.createRow(r++);
            sum.createCell(6).setCellValue("合计");
            sum.createCell(8).setCellValue(qtySum.doubleValue());
            sum.createCell(10).setCellValue(amtSum.doubleValue());
            Row foot = sheet.createRow(r);
            foot.createCell(0).setCellValue("付款时间：" + nullToEmpty(batch.getPayTime())
                    + "\n积分：" + nullToEmpty(batch.getMemberName()) + nullToEmpty(batch.getMemberMobile())
                    + (StringUtils.hasText(batch.getSalesperson()) ? ("\n营业员：" + batch.getSalesperson()) : ""));
            wb.write(out);
            return out.toByteArray();
        }
    }

    public byte[] writeReviewSheet(OrderBatch batch) throws Exception {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("核对汇总");
            Row h = sheet.createRow(0);
            String[] cols = {"序号", "收件人", "手机", "地址", "产品", "商品编码", "数量", "单价", "金额", "地址状态", "说明", "商品匹配", "可导入"};
            for (int i = 0; i < cols.length; i++) {
                h.createCell(i).setCellValue(cols[i]);
            }
            int r = 1;
            for (OrderLine line : batch.getLines()) {
                Row row = sheet.createRow(r++);
                row.createCell(0).setCellValue(line.getSeq());
                row.createCell(1).setCellValue(line.getReceiverName());
                row.createCell(2).setCellValue(line.getReceiverMobile());
                row.createCell(3).setCellValue(StringUtils.hasText(line.getFullAddress())
                        ? line.getFullAddress() : line.getRawAddress());
                row.createCell(4).setCellValue(line.getProductName());
                row.createCell(5).setCellValue(line.getGoodsCode());
                if (line.getQuantity() != null) {
                    row.createCell(6).setCellValue(line.getQuantity().doubleValue());
                }
                if (line.getUnitPrice() != null) {
                    row.createCell(7).setCellValue(line.getUnitPrice().doubleValue());
                }
                BigDecimal amt = line.getAmount();
                if (amt == null && line.getUnitPrice() != null && line.getQuantity() != null) {
                    amt = line.getUnitPrice().multiply(line.getQuantity());
                }
                if (amt != null) {
                    row.createCell(8).setCellValue(amt.doubleValue());
                }
                row.createCell(9).setCellValue(line.getAddressStatus().name());
                row.createCell(10).setCellValue(line.getAddressNote());
                row.createCell(11).setCellValue(line.getGoodsMatchNote());
                row.createCell(12).setCellValue(line.importable() ? "是" : "否");
            }
            Sheet sku = wb.createSheet("货品汇总");
            Row sh = sku.createRow(0);
            sh.createCell(0).setCellValue("产品名称");
            sh.createCell(1).setCellValue("可导入数量合计");
            sh.createCell(2).setCellValue("全部数量合计");
            java.util.Map<String, BigDecimal[]> map = new java.util.LinkedHashMap<>();
            for (OrderLine line : batch.getLines()) {
                String name = StringUtils.hasText(line.getProductName()) ? line.getProductName() : "(空)";
                BigDecimal[] arr = map.computeIfAbsent(name, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                BigDecimal q = line.getQuantity() == null ? BigDecimal.ZERO : line.getQuantity();
                arr[1] = arr[1].add(q);
                if (line.importable()) {
                    arr[0] = arr[0].add(q);
                }
            }
            int sr = 1;
            for (var e : map.entrySet()) {
                Row row = sku.createRow(sr++);
                row.createCell(0).setCellValue(e.getKey());
                row.createCell(1).setCellValue(e.getValue()[0].doubleValue());
                row.createCell(2).setCellValue(e.getValue()[1].doubleValue());
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    /** 仅写入 OK/FIXED 行。 */
    public byte[] writeErpSheet(OrderBatch batch, String tradeNoPrefix) throws Exception {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("导入模板");
            Row header = sheet.createRow(0);
            for (int i = 0; i < ERP_HEADERS.length; i++) {
                header.createCell(i).setCellValue(ERP_HEADERS[i]);
            }
            String payTime = StringUtils.hasText(batch.getPayTime())
                    ? normalizePayTime(batch.getPayTime())
                    : LocalDateTime.now().format(PAY_FMT);
            String prefix = StringUtils.hasText(tradeNoPrefix) ? tradeNoPrefix : "XLT";
            String day = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
            int r = 1;
            int seq = 1;
            List<OrderLine> lines = batch.getLines();
            for (OrderLine line : lines) {
                if (!line.importable()) {
                    continue;
                }
                Row row = sheet.createRow(r++);
                String tradeNo = prefix + day + String.format("%04d", seq++);
                row.createCell(0).setCellValue(tradeNo);
                row.createCell(1).setCellValue(firstNonBlank(batch.getMemberName(), line.getSenderName()));
                row.createCell(2).setCellValue(firstNonBlank(batch.getMemberMobile(), line.getSenderMobile()));
                row.createCell(3).setCellValue(line.getReceiverName());
                row.createCell(4).setCellValue(line.getReceiverMobile());
                row.createCell(5).setCellValue(line.getReceiverMobile());
                row.createCell(6).setCellValue(StringUtils.hasText(line.getFullAddress())
                        ? line.getFullAddress() : line.getRawAddress());
                row.createCell(7).setCellValue(firstNonBlank(line.getSenderMobile(), "4000005181"));
                row.createCell(8).setCellValue(line.getGoodsCode());
                row.createCell(9).setCellValue(line.getProductName());
                row.createCell(10).setCellValue(nullToEmpty(line.getGoodsSpec()));
                if (line.getQuantity() != null) {
                    row.createCell(11).setCellValue(line.getQuantity().doubleValue());
                }
                BigDecimal price = line.getUnitPrice();
                if (price == null && line.getAmount() != null && line.getQuantity() != null
                        && line.getQuantity().compareTo(BigDecimal.ZERO) > 0) {
                    price = line.getAmount().divide(line.getQuantity(), 2, java.math.RoundingMode.HALF_UP);
                }
                if (price != null) {
                    row.createCell(12).setCellValue(price.doubleValue());
                }
                row.createCell(13).setCellValue(0);
                row.createCell(14).setCellValue(payTime);
                BigDecimal payAmount = line.getAmount();
                if (payAmount == null && price != null && line.getQuantity() != null) {
                    payAmount = price.multiply(line.getQuantity());
                }
                if (payAmount != null) {
                    row.createCell(15).setCellValue(payAmount.doubleValue());
                }
                row.createCell(16).setCellValue("线下支付");
                String sellerMsg = line.getRemark();
                if (line.getAddressStatus() == OrderAddressStatus.FIXED && StringUtils.hasText(line.getAddressNote())) {
                    sellerMsg = (StringUtils.hasText(sellerMsg) ? sellerMsg + "；" : "") + line.getAddressNote();
                }
                row.createCell(17).setCellValue(sellerMsg);
                row.createCell(18).setCellValue("");
                row.createCell(25).setCellValue(nullToEmpty(batch.getSalesperson()));
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static String normalizePayTime(String raw) {
        String s = raw.replace("：", ":").trim();
        // 仅有时分时补当天日期
        if (s.matches("\\d{1,2}:\\d{2}(/\\d{1,2}:\\d{2})?")) {
            String first = s.split("/")[0].trim();
            return LocalDateTime.now().toLocalDate() + " " + (first.length() == 4 ? "0" + first : first) + ":00";
        }
        return s;
    }

    private static String firstNonBlank(String a, String b) {
        if (StringUtils.hasText(a)) {
            return a;
        }
        return b == null ? "" : b;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
