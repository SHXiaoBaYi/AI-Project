package com.base.admin.robot.order;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把群里发来的订单文件解析成标准订单文本，供后续生成发货单和 ERP 导入表。
 */
@Component
public class OrderFileContentParser {

    private final OrderShipSheetParser shipSheetParser;
    private final OrderTextParser textParser;
    private final DataFormatter formatter = new DataFormatter();

    public OrderFileContentParser(OrderShipSheetParser shipSheetParser, OrderTextParser textParser) {
        this.shipSheetParser = shipSheetParser;
        this.textParser = textParser;
    }

    public List<String> parseRecognizedText(String text) {
        List<String> table = parseTranscribedShipTable(text);
        if (!table.isEmpty()) {
            return table;
        }
        List<String> labeled = normalizeTexts(text);
        if (!labeled.isEmpty()) {
            return labeled;
        }
        if (StringUtils.hasText(text) && text.contains("收件人") && text.contains("地址")
                && (text.contains("产品") || text.contains("件"))) {
            return List.of(text.trim());
        }
        return List.of();
    }

    public static boolean looksLikeImage(String fileName, byte[] bytes) {
        String ext = "";
        if (StringUtils.hasText(fileName)) {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0 && dot < fileName.length() - 1) {
                ext = fileName.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
            }
        }
        if (ext.equals("png") || ext.equals("jpg") || ext.equals("jpeg") || ext.equals("gif")
                || ext.equals("bmp") || ext.equals("webp")) {
            return true;
        }
        if (bytes == null || bytes.length < 4) {
            return false;
        }
        return (bytes[0] == (byte) 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47)
                || (bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xD8)
                || (bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F')
                || (bytes[0] == 'B' && bytes[1] == 'M')
                || (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[8] == 'W' && bytes[9] == 'E');
    }

    public static String imageMime(String fileName, byte[] bytes) {
        if (bytes != null && bytes.length >= 3 && bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xD8) {
            return "image/jpeg";
        }
        if (bytes != null && bytes.length >= 4 && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F') {
            return "image/gif";
        }
        if (bytes != null && bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I') {
            return "image/webp";
        }
        if (StringUtils.hasText(fileName) && fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".jpg")) {
            return "image/jpeg";
        }
        if (StringUtils.hasText(fileName) && fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".jpeg")) {
            return "image/jpeg";
        }
        return "image/png";
    }

    /** 抽出文件里的原文，供发货单单聊先交给 AI 识别。图片不走这里。 */
    public String extractPlain(String fileName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        return extractText(extension(fileName), fileName, bytes);
    }

    public List<String> parseToOrderTexts(String fileName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return List.of();
        }
        String ext = extension(fileName);
        try {
            if (isExcel(ext, bytes)) {
                List<String> fromSheet = parseExcel(bytes);
                if (!fromSheet.isEmpty()) {
                    return fromSheet;
                }
            }
            String text = extractText(ext, fileName, bytes);
            return normalizeTexts(text);
        } catch (Exception ex) {
            String text = extractText(ext, fileName, bytes);
            return normalizeTexts(text);
        }
    }

    /** 解析发货单或通用订单表，并记下每行在 Excel 里的位置，供回写补全结果。 */
    public OrderBatch parseOrderBatch(byte[] bytes) throws Exception {
        OrderBatch ship = shipSheetParser.parse(bytes);
        if (ship.getLines() != null && !ship.getLines().isEmpty()) {
            return ship;
        }
        return parseGenericTable(bytes);
    }

    private List<String> parseExcel(byte[] bytes) throws Exception {
        OrderBatch batch = parseOrderBatch(bytes);
        if (batch.getLines() != null && !batch.getLines().isEmpty()) {
            return batchToTexts(batch);
        }
        return List.of();
    }

    private OrderBatch parseGenericTable(byte[] bytes) throws Exception {
        OrderBatch batch = new OrderBatch();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                Sheet sheet = wb.getSheetAt(s);
                if (sheet == null) {
                    continue;
                }
                readSheet(sheet, batch, s);
            }
        }
        return batch;
    }

    private void readSheet(Sheet sheet, OrderBatch batch, int sheetIndex) {
        int headerIdx = -1;
        Map<String, Integer> col = Map.of();
        int scan = Math.min(sheet.getLastRowNum(), 12);
        for (int i = 0; i <= scan; i++) {
            Row row = sheet.getRow(i);
            if (row == null) {
                continue;
            }
            Map<String, Integer> mapped = mapHeader(row);
            if (mapped.containsKey("receiver") || mapped.containsKey("address") || mapped.containsKey("product")) {
                headerIdx = i;
                col = mapped;
                break;
            }
        }
        if (headerIdx < 0) {
            return;
        }
        promoteSinglePhoneColumn(col);
        String[] titleSender = senderAboveHeader(sheet, headerIdx);
        String productHeader = headerText(sheet, headerIdx, col.get("product"));
        boolean productHeaderIsDefault = defaultProductHeader(productHeader);
        OrderLine last = null;
        for (int r = headerIdx + 1; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            String receiver = cell(row, col.get("receiver"));
            String address = cell(row, col.get("address"));
            String product = cell(row, col.get("product"));
            String altReceiver = cell(row, col.get("altReceiver"));
            if (productHeaderIsDefault) {
                product = StringUtils.hasText(product) ? product : productHeader;
            }
            if (!StringUtils.hasText(receiver) && !StringUtils.hasText(address) && !StringUtils.hasText(product)
                    && !StringUtils.hasText(altReceiver)) {
                continue;
            }
            if (!StringUtils.hasText(address) && !StringUtils.hasText(receiver) && !StringUtils.hasText(altReceiver)) {
                continue;
            }
            OrderLine line = new OrderLine();
            line.setSenderName(first(cell(row, col.get("sender")), first(titleSender[0], last == null ? "" : last.getSenderName())));
            line.setSenderMobile(first(cell(row, col.get("senderMobile")), first(titleSender[1], last == null ? "" : last.getSenderMobile())));
            String receiverMobile = cell(row, col.get("receiverMobile"));
            if (!StringUtils.hasText(receiverMobile) && !col.containsKey("receiverMobile")) {
                receiverMobile = cell(row, col.get("senderMobile"));
            }
            String[] alt = OrderAddressEngine.splitNameMobile(altReceiver);
            if (StringUtils.hasText(alt[0]) && phoneOk(alt[1])) {
                receiver = alt[0];
                if (!phoneOk(receiverMobile)) {
                    receiverMobile = alt[1];
                }
            } else if (!phoneOk(receiverMobile) && phoneOk(alt[1])) {
                receiverMobile = alt[1];
            }
            line.setReceiverName(first(receiver, last == null ? "" : last.getReceiverName()));
            line.setReceiverMobile(first(receiverMobile, last == null ? "" : last.getReceiverMobile()));
            line.setRawAddress(first(address, last == null ? "" : last.getRawAddress()));
            line.setProductName(product);
            line.setOriginalProductName(product);
            line.setSheetIndex(sheetIndex);
            line.setSheetRow(r);
            line.setHeaderRow(headerIdx);
            if (col.get("address") != null) {
                line.setAddressCol(col.get("address"));
            }
            if (col.get("product") != null) {
                line.setProductCol(col.get("product"));
            }
            String qtyText = cell(row, col.get("quantity"));
            String remark = cell(row, col.get("remark"));
            String qtyInRemark = quantityInRemark(remark);
            if (!StringUtils.hasText(qtyText) && StringUtils.hasText(qtyInRemark)) {
                qtyText = qtyInRemark;
                remark = "";
            }
            line.setQuantity(decimal(qtyText));
            line.setQuantityStated(StringUtils.hasText(qtyText));
            if (StringUtils.hasText(remark) && !remark.equals(product)) {
                line.setRemark(remark);
            }
            if (!StringUtils.hasText(line.getRawAddress())) {
                continue;
            }
            batch.getLines().add(line);
            last = line;
            String pay = cell(row, col.get("pay"));
            if (StringUtils.hasText(pay)) {
                batch.setPayTime(pay);
            }
            String member = cell(row, col.get("member"));
            if (StringUtils.hasText(member)) {
                batch.setMemberMobile(member);
            }
            String sales = cell(row, col.get("sales"));
            if (StringUtils.hasText(sales)) {
                batch.setSalesperson(sales);
            }
        }
    }

    private Map<String, Integer> mapHeader(Row row) {
        Map<String, Integer> map = new LinkedHashMap<>();
        int phoneSeen = 0;
        for (Cell cell : row) {
            String v = formatter.formatCellValue(cell).trim().replace(" ", "");
            if (!StringUtils.hasText(v)) {
                continue;
            }
            int idx = cell.getColumnIndex();
            if (v.contains("发件人电话") || v.contains("发件电话") || v.contains("寄件电话")) {
                map.put("senderMobile", idx);
            } else if (v.contains("收件人电话") || v.contains("收件电话") || v.contains("联系电话")) {
                map.put("receiverMobile", idx);
            } else if (v.equals("电话") || v.contains("手机")) {
                phoneSeen++;
                map.put(phoneSeen == 1 ? "senderMobile" : "receiverMobile", idx);
            } else if (v.contains("发件人") || v.contains("寄件人")) {
                map.put("sender", idx);
            } else if (v.contains("收件人") || v.contains("收货人") || v.equals("姓名") || v.equals("名字")) {
                map.putIfAbsent("receiver", idx);
            } else if (v.contains("接收人") || v.contains("代收人")) {
                map.put("altReceiver", idx);
            } else if (v.contains("地址")) {
                map.put("address", idx);
            } else if (v.contains("产品") || v.contains("商品") || v.contains("品名") || defaultProductHeader(v)) {
                map.putIfAbsent("product", idx);
            } else if (v.contains("数量") || v.contains("份数") || v.equals("件数")) {
                map.put("quantity", idx);
            } else if (v.contains("备注")) {
                map.put("remark", idx);
            } else if (v.contains("积分") || v.contains("会员")) {
                map.put("member", idx);
            } else if (v.contains("营业员") || v.contains("销售员") || v.equals("销售")) {
                map.put("sales", idx);
            } else if (v.contains("付款") || v.contains("款已付")) {
                map.put("pay", idx);
            }
        }
        return map;
    }

    private String extractText(String ext, String fileName, byte[] bytes) {
        try {
            return switch (ext) {
                case "txt", "csv", "md", "json" -> decodeText(bytes);
                case "docx" -> docx(bytes);
                case "doc", "wps" -> doc(bytes);
                case "pdf" -> pdf(bytes);
                case "xlsx", "xls", "xlsm" -> excelDump(bytes);
                default -> byMagic(fileName, bytes);
            };
        } catch (Exception ex) {
            return "";
        }
    }

    private String byMagic(String fileName, byte[] bytes) throws Exception {
        if (bytes.length >= 4 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F') {
            return pdf(bytes);
        }
        if (bytes.length >= 2 && bytes[0] == 'P' && bytes[1] == 'K') {
            try {
                List<String> excel = parseExcel(bytes);
                if (!excel.isEmpty()) {
                    return String.join("\n\n", excel);
                }
            } catch (Exception ignored) {
                // try word
            }
            try {
                return docx(bytes);
            } catch (Exception ignored) {
                return "";
            }
        }
        if (bytes.length >= 4 && (bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF) {
            try {
                return excelDump(bytes);
            } catch (Exception ignored) {
                return doc(bytes);
            }
        }
        return decodeText(bytes);
    }

    private String excelDump(byte[] bytes) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                Sheet sheet = wb.getSheetAt(s);
                if (sheet == null) {
                    continue;
                }
                for (Row row : sheet) {
                    if (row == null) {
                        continue;
                    }
                    List<String> cells = new ArrayList<>();
                    for (Cell cell : row) {
                        String value = formatter.formatCellValue(cell).trim();
                        if (!value.isEmpty()) {
                            cells.add(value);
                        }
                    }
                    if (!cells.isEmpty()) {
                        sb.append(String.join(" ", cells)).append('\n');
                    }
                }
            }
        }
        return sb.toString();
    }

    /**
     * 视觉模型把发货单全图转成表格时，按表头把每一行货品收成标准订单。
     * 报单、审单、生成 ERP 都读这些标准订单。
     */
    private static final Pattern SHEET_POINTS = Pattern.compile("积分到?\\s*[:：]?\\s*(\\d{4,})");
    private static final Pattern SHEET_SALES = Pattern.compile(
            "(?:营业员|销售员|客服(?!部))\\s*[:：\\-]?\\s*([\\u4e00-\\u9fa5A-Za-z0-9]{1,12})");

    private List<String> parseTranscribedShipTable(String text) {
        if (!StringUtils.hasText(text)) {
            return List.of();
        }
        String body = text.replace("\r\n", "\n").replace('\r', '\n')
                .replace("```tsv", "").replace("```markdown", "").replace("```", "");
        String[] lines = body.split("\n");
        int headerAt = -1;
        String[] header = null;
        for (int i = 0; i < lines.length; i++) {
            String[] cells = splitTableRow(lines[i]);
            String joined = String.join("", cells).replace(" ", "");
            boolean party = joined.contains("收件人") || joined.contains("收货人");
            boolean address = joined.contains("地址");
            boolean product = joined.contains("产品") || joined.contains("商品") || joined.contains("品名");
            if (party && address && product && cells.length >= 4) {
                headerAt = i;
                header = cells;
                break;
            }
        }
        if (headerAt < 0 || header == null) {
            return List.of();
        }
        int sender = -1;
        int senderMobile = -1;
        int receiver = -1;
        int receiverMobile = -1;
        int address = -1;
        int product = -1;
        int quantity = -1;
        int remark = -1;
        for (int i = 0; i < header.length; i++) {
            String v = header[i] == null ? "" : header[i].replaceAll("\\s+", "");
            if (v.contains("发件人") || v.contains("发货人") || v.contains("寄件人")) {
                sender = i;
            } else if (v.contains("收件人") || v.contains("收货人")) {
                receiver = i;
            } else if (v.contains("地址")) {
                address = i;
            } else if (v.contains("产品") || v.contains("商品") || v.contains("品名")) {
                product = i;
            } else if (v.contains("数量")) {
                quantity = i;
            } else if (v.contains("备注")) {
                remark = i;
            } else if (v.contains("电话") || v.contains("手机")) {
                if (receiver >= 0 && receiverMobile < 0) {
                    receiverMobile = i;
                } else if (senderMobile < 0) {
                    senderMobile = i;
                }
            }
        }
        OrderBatch batch = new OrderBatch();
        String salesperson = salespersonOf(lines, 0, headerAt);
        List<String> logicalRows = joinWrappedTableRows(lines, headerAt + 1);
        for (String rawRow : logicalRows) {
            String raw = rawRow == null ? "" : rawRow.trim();
            if (!StringUtils.hasText(raw) || isTableSeparator(raw)) {
                continue;
            }
            if (absorbSheetMeta(batch, raw)) {
                continue;
            }
            String[] cells = alignShipRow(splitTableRow(raw), header.length, sender, senderMobile,
                    receiver, receiverMobile, address, product, quantity, remark);
            cells = fitAddressCells(cells, header.length, address);
            if (cells.length < 4) {
                absorbPoints(batch, raw);
                continue;
            }
            OrderLine line = new OrderLine();
            line.setSenderName(tableCell(cells, sender));
            line.setSenderMobile(tableCell(cells, senderMobile));
            line.setReceiverName(tableCell(cells, receiver));
            line.setReceiverMobile(tableCell(cells, receiverMobile));
            line.setRawAddress(tableCell(cells, address));
            line.setProductName(tableCell(cells, product));
            line.setRemark(tableCell(cells, remark));
            String qtyText = tableCell(cells, quantity);
            if (!StringUtils.hasText(line.getReceiverMobile())) {
                String[] nm = OrderAddressEngine.splitNameMobile(line.getReceiverName());
                if (StringUtils.hasText(nm[1])) {
                    line.setReceiverName(nm[0]);
                    line.setReceiverMobile(nm[1]);
                }
            }
            if (!StringUtils.hasText(line.getSenderMobile())) {
                String[] nm = OrderAddressEngine.splitNameMobile(line.getSenderName());
                if (StringUtils.hasText(nm[1])) {
                    line.setSenderName(nm[0]);
                    line.setSenderMobile(nm[1]);
                }
            }
            if (!StringUtils.hasText(line.getProductName()) || !StringUtils.hasText(line.getRawAddress())) {
                absorbPoints(batch, raw);
                continue;
            }
            if (isSummaryProduct(line.getProductName()) || raw.contains("共计") || raw.contains("应付")) {
                absorbPoints(batch, raw);
                continue;
            }
            line.setRawAddress(OrderTextParser.cutProduct(line.getRawAddress(), line.getProductName()));
            OrderTextParser.keepReceiverNote(line);
            line.setQuantity(StringUtils.hasText(qtyText) ? decimal(qtyText) : BigDecimal.ONE);
            line.setQuantityStated(StringUtils.hasText(qtyText));
            if (!StringUtils.hasText(line.getSenderName()) && !batch.getLines().isEmpty()) {
                OrderLine prev = batch.getLines().get(batch.getLines().size() - 1);
                line.setSenderName(prev.getSenderName());
                line.setSenderMobile(prev.getSenderMobile());
            }
            batch.getLines().add(line);
        }
        if (StringUtils.hasText(salesperson) && !StringUtils.hasText(batch.getSalesperson())) {
            batch.setSalesperson(salesperson);
        }
        return batch.getLines().isEmpty() ? List.of() : batchToTexts(batch);
    }

    private static boolean absorbSheetMeta(OrderBatch batch, String raw) {
        String t = raw.trim();
        if (t.startsWith("营业员") || t.startsWith("销售员") || t.startsWith("销售：") || t.startsWith("销售:")) {
            String name = salespersonOf(t);
            if (StringUtils.hasText(name)) {
                batch.setSalesperson(name);
            }
            return true;
        }
        if (t.startsWith("积分") || t.startsWith("款已付") || t.startsWith("款扣")
                || t.startsWith("合计") || t.startsWith("总件") || t.startsWith("共计")
                || t.startsWith("应付") || t.startsWith("付款") || t.startsWith("备注")) {
            absorbPoints(batch, t);
            if (t.startsWith("款已付") || t.startsWith("款扣")) {
                batch.setPayTime(t.replaceFirst("^款(已付|扣\\S*)\\s*[:：]?\\s*", "").trim());
            }
            return true;
        }
        if (t.contains("共计") || t.contains("应付") || t.contains("积分到")) {
            absorbPoints(batch, t);
            return true;
        }
        return false;
    }

    private static void absorbPoints(OrderBatch batch, String raw) {
        Matcher matcher = SHEET_POINTS.matcher(raw == null ? "" : raw);
        if (matcher.find()) {
            batch.setMemberMobile(matcher.group(1));
        }
    }

    private static String salespersonOf(String[] lines, int from, int to) {
        String name = "";
        int end = Math.min(to, lines.length);
        for (int i = Math.max(0, from); i < end; i++) {
            String found = salespersonOf(lines[i]);
            if (StringUtils.hasText(found)) {
                name = found;
            }
        }
        return name;
    }

    private static String salespersonOf(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        Matcher matcher = SHEET_SALES.matcher(raw.trim());
        if (!matcher.find()) {
            return "";
        }
        return matcher.group(1) == null ? "" : matcher.group(1).trim();
    }

    /** 已经写成「收件人 / 地址：」的订单块。图片原文表格不算。 */
    public static boolean isStructuredOrder(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        return text.contains("地址：")
                && (text.contains("收件人") || text.contains("收货人"))
                && (text.contains("产品") || text.contains("件"));
    }

    private static boolean isSummaryProduct(String product) {
        return product.contains(",") || product.contains("，") || product.contains("共计") || product.contains("合计");
    }

    private static boolean isTableSeparator(String raw) {
        String t = raw.replace("|", "").replace("-", "").replace(":", "").replace(" ", "").trim();
        return t.isEmpty() && raw.contains("-");
    }

    private static boolean looksLikeAddress(String cell) {
        if (!StringUtils.hasText(cell)) {
            return false;
        }
        return cell.contains("省") || cell.contains("市") || cell.contains("区") || cell.contains("县")
                || cell.contains("州") || cell.contains("镇") || cell.contains("乡") || cell.contains("村")
                || cell.contains("路") || cell.contains("街") || cell.contains("号") || cell.contains("小区")
                || cell.contains("花园") || cell.contains("苑");
    }

    /** 地址被空格拆开时，把仍像地址的相邻格并回地址列，避免商品列错位。 */
    private static String[] fitAddressCells(String[] cells, int headerLen, int addressIdx) {
        if (cells == null || headerLen <= 0 || addressIdx < 0 || addressIdx >= cells.length
                || cells.length <= headerLen) {
            return cells == null ? new String[0] : cells;
        }
        int end = addressIdx;
        int extra = cells.length - headerLen;
        while (end + 1 < cells.length && end - addressIdx < extra && looksLikeAddress(cells[end + 1])) {
            end++;
        }
        if (end == addressIdx) {
            return cells;
        }
        StringBuilder addr = new StringBuilder();
        for (int i = addressIdx; i <= end; i++) {
            if (addr.length() > 0) {
                addr.append(' ');
            }
            addr.append(cells[i] == null ? "" : cells[i].trim());
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < addressIdx; i++) {
            out.add(cells[i]);
        }
        out.add(addr.toString());
        for (int i = end + 1; i < cells.length; i++) {
            out.add(cells[i]);
        }
        return out.toArray(String[]::new);
    }

    /**
     * 拍照转写常把地址按空格拆开，列数会多于表头。用两个电话把发件人、收货人、地址、商品、数量对齐回去。
     */
    static String[] alignShipRow(String[] cells, int headerLen, int sender, int senderMobile, int receiver,
                                 int receiverMobile, int address, int product, int quantity, int remarkIdx) {
        if (cells == null || headerLen < 4 || address < 0 || product < 0) {
            return cells == null ? new String[0] : cells;
        }
        List<Integer> phones = new ArrayList<>();
        for (int i = 0; i < cells.length; i++) {
            if (isMobileCell(cells[i])) {
                phones.add(i);
            }
        }
        if (phones.size() < 2) {
            return cells;
        }
        int firstPhone = phones.get(0);
        int secondPhone = phones.get(1);
        String[] aligned = new String[headerLen];
        java.util.Arrays.fill(aligned, "");
        putCell(aligned, sender, stripPhone(joinCells(cells, leadingNameStart(cells, firstPhone), firstPhone + 1)));
        putCell(aligned, senderMobile, phoneIn(cells[firstPhone]));
        putCell(aligned, receiver, stripPhone(joinCells(cells, firstPhone + 1, secondPhone + 1)));
        putCell(aligned, receiverMobile, phoneIn(cells[secondPhone]));
        List<String> tail = new ArrayList<>();
        for (int i = secondPhone + 1; i < cells.length; i++) {
            if (StringUtils.hasText(cells[i])) {
                tail.add(cells[i].trim());
            }
        }
        String remark = "";
        while (!tail.isEmpty() && !isPlainNumber(tail.get(tail.size() - 1))) {
            remark = joinRemark(tail.remove(tail.size() - 1), remark);
        }
        List<String> numbers = new ArrayList<>();
        while (!tail.isEmpty() && isPlainNumber(tail.get(tail.size() - 1))) {
            numbers.add(0, tail.remove(tail.size() - 1));
        }
        String productName = "";
        if (!tail.isEmpty() && !looksLikeAddress(tail.get(tail.size() - 1))) {
            productName = tail.remove(tail.size() - 1);
        }
        putCell(aligned, address, String.join(" ", tail));
        putCell(aligned, product, productName);
        putCell(aligned, quantity, quantityFromNumbers(numbers));
        putCell(aligned, remarkIdx, remark);
        return aligned;
    }

    private static int leadingNameStart(String[] cells, int phoneAt) {
        int start = 0;
        if (phoneAt > 0 && cells[0] != null && cells[0].trim().matches("\\d{1,4}")) {
            start = 1;
        }
        return Math.min(start, phoneAt);
    }

    private static String quantityFromNumbers(List<String> numbers) {
        if (numbers == null || numbers.isEmpty()) {
            return "";
        }
        if (numbers.size() >= 3) {
            return numbers.get(numbers.size() - 2);
        }
        String qty = numbers.get(0);
        for (String number : numbers) {
            if (number.matches("\\d{1,3}")) {
                qty = number;
            }
        }
        return qty;
    }

    private static final Pattern MOBILE_IN_CELL = Pattern.compile("(?:1\\d{10}|400\\d{7,8})");

    private static boolean isMobileCell(String cell) {
        return StringUtils.hasText(phoneIn(cell));
    }

    /** 纯手机号，或「小巴依4000005181」这种姓名和电话粘在一起。 */
    private static String phoneIn(String cell) {
        if (!StringUtils.hasText(cell)) {
            return "";
        }
        Matcher matcher = MOBILE_IN_CELL.matcher(cell);
        if (!matcher.find()) {
            return "";
        }
        String phone = matcher.group();
        String rest = cell.replace(phone, "").replaceAll("[\\s:：\\-]", "");
        if (!rest.isEmpty() && !rest.matches("[\\u4e00-\\u9fa5A-Za-z·]{1,12}")) {
            return "";
        }
        return phone;
    }

    private static String stripPhone(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        return MOBILE_IN_CELL.matcher(text).replaceAll("").trim();
    }

    private static boolean isPlainNumber(String cell) {
        return StringUtils.hasText(cell) && cell.trim().matches("\\d+(?:\\.\\d+)?");
    }

    private static String joinCells(String[] cells, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, from); i < to && i < cells.length; i++) {
            if (!StringUtils.hasText(cells[i])) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(cells[i].trim());
        }
        return sb.toString();
    }

    private static String joinRemark(String token, String remark) {
        if (!StringUtils.hasText(remark)) {
            return token;
        }
        return token + " " + remark;
    }

    private static void putCell(String[] cells, int idx, String value) {
        if (cells == null || idx < 0 || idx >= cells.length) {
            return;
        }
        cells[idx] = value == null ? "" : value.trim();
    }

    /** 地址太长被转到下一行时，并回上一行，避免少收靠下的订单。 */
    private static List<String> joinWrappedTableRows(String[] lines, int from) {
        List<String> rows = new ArrayList<>();
        if (lines == null) {
            return rows;
        }
        for (int i = Math.max(0, from); i < lines.length; i++) {
            String raw = lines[i] == null ? "" : lines[i].trim();
            if (!StringUtils.hasText(raw) || isTableSeparator(raw)) {
                continue;
            }
            boolean meta = raw.startsWith("营业员") || raw.startsWith("销售") || raw.contains("共计")
                    || raw.contains("应付") || raw.contains("积分到") || raw.contains("合计");
            boolean hasPhone = raw.matches(".*(?:1\\d{10}|400\\d{7,8}).*");
            if (!meta && !hasPhone && !rows.isEmpty() && !rows.get(rows.size() - 1).contains("共计")
                    && !rows.get(rows.size() - 1).contains("积分到")) {
                rows.set(rows.size() - 1, rows.get(rows.size() - 1) + " " + raw);
            } else {
                rows.add(raw);
            }
        }
        return rows;
    }

    private static String[] splitTableRow(String line) {
        if (!StringUtils.hasText(line)) {
            return new String[0];
        }
        String text = line.trim().replace('\u3000', ' ');
        if (text.contains("\t")) {
            String[] tabbed = text.split("\t", -1);
            if (tabbed.length >= 6) {
                return tabbed;
            }
        }
        if (text.contains("|")) {
            String[] cells = text.split("\\|", -1);
            List<String> kept = new ArrayList<>();
            for (String cell : cells) {
                kept.add(cell == null ? "" : cell.trim());
            }
            while (!kept.isEmpty() && !StringUtils.hasText(kept.get(0))) {
                kept.remove(0);
            }
            while (!kept.isEmpty() && !StringUtils.hasText(kept.get(kept.size() - 1))) {
                kept.remove(kept.size() - 1);
            }
            return kept.toArray(String[]::new);
        }
        if (text.matches(".*\\s{2,}.*")) {
            return text.split("\\s{2,}", -1);
        }
        String[] bySpace = text.split("\\s+");
        if (bySpace.length >= 6) {
            return bySpace;
        }
        return new String[]{text};
    }

    private static String tableCell(String[] cells, int idx) {
        if (cells == null || idx < 0 || idx >= cells.length || cells[idx] == null) {
            return "";
        }
        return cells[idx].trim();
    }

    private List<String> normalizeTexts(String text) {
        if (!StringUtils.hasText(text)) {
            return List.of();
        }
        String body = text.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (body.contains(",") && body.contains("收件人") && !body.contains("收件人：") && !body.contains("收件人:")) {
            List<String> csv = parseCsv(body);
            if (!csv.isEmpty()) {
                return csv;
            }
        }
        List<String> blocks = splitBlocks(body);
        List<String> out = new ArrayList<>();
        for (String block : blocks) {
            if (textParser.looksLikeOrderText(block) || (block.contains("收件人") && block.contains("地址"))) {
                out.add(block);
            }
        }
        if (out.isEmpty() && (textParser.looksLikeOrderText(body) || (body.contains("收件人") && body.contains("地址")))) {
            out.add(body);
        }
        return out;
    }

    private List<String> parseCsv(String body) {
        String[] lines = body.split("\n");
        if (lines.length < 2) {
            return List.of();
        }
        String[] header = splitCsvLine(lines[0]);
        Map<String, Integer> col = new LinkedHashMap<>();
        for (int i = 0; i < header.length; i++) {
            String v = header[i].trim().replace(" ", "");
            if (v.contains("发件人") || v.contains("寄件人")) {
                col.put("sender", i);
            } else if (v.contains("收件人") || v.contains("收货人")) {
                col.put("receiver", i);
            } else if (v.contains("地址")) {
                col.put("address", i);
            } else if (v.contains("产品") || v.contains("商品") || v.contains("品名")) {
                col.put("product", i);
            } else if (v.contains("数量")) {
                col.put("quantity", i);
            } else if (v.contains("电话") || v.contains("手机")) {
                col.putIfAbsent(col.containsKey("receiver") ? "receiverMobile" : "senderMobile", i);
            }
        }
        if (!col.containsKey("receiver") && !col.containsKey("address")) {
            return List.of();
        }
        OrderBatch batch = new OrderBatch();
        for (int r = 1; r < lines.length; r++) {
            if (!StringUtils.hasText(lines[r])) {
                continue;
            }
            String[] cells = splitCsvLine(lines[r]);
            OrderLine line = new OrderLine();
            line.setSenderName(csvCell(cells, col.get("sender")));
            line.setSenderMobile(csvCell(cells, col.get("senderMobile")));
            line.setReceiverName(csvCell(cells, col.get("receiver")));
            line.setReceiverMobile(csvCell(cells, col.get("receiverMobile")));
            line.setRawAddress(csvCell(cells, col.get("address")));
            line.setProductName(csvCell(cells, col.get("product")));
            line.setQuantity(decimal(csvCell(cells, col.get("quantity"))));
            if (!StringUtils.hasText(line.getProductName()) || !StringUtils.hasText(line.getRawAddress())) {
                continue;
            }
            batch.getLines().add(line);
        }
        return batch.getLines().isEmpty() ? List.of() : batchToTexts(batch);
    }

    private static String[] splitCsvLine(String line) {
        return line.split("[,，\t]", -1);
    }

    private static String csvCell(String[] cells, Integer idx) {
        if (cells == null || idx == null || idx < 0 || idx >= cells.length) {
            return "";
        }
        return cells[idx] == null ? "" : cells[idx].trim();
    }

    static List<String> splitBlocks(String text) {
        String[] lines = text.split("\n");
        List<String> blocks = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean sawSender = false;
        for (String line : lines) {
            String t = line == null ? "" : line.trim();
            if (t.startsWith("发件人") && cur.length() > 0) {
                blocks.add(cur.toString().trim());
                cur.setLength(0);
            }
            if (t.startsWith("发件人")) {
                sawSender = true;
            }
            cur.append(line).append('\n');
        }
        if (cur.length() > 0) {
            blocks.add(cur.toString().trim());
        }
        if (!sawSender) {
            return List.of(text.trim());
        }
        return blocks;
    }

    static List<String> batchToTexts(OrderBatch batch) {
        Map<String, List<OrderLine>> groups = new LinkedHashMap<>();
        for (OrderLine line : batch.getLines()) {
            if (line == null) {
                continue;
            }
            String key = first(line.getSenderMobile(), first(batch.getMemberMobile(), first(line.getReceiverMobile(), line.getReceiverName())));
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(line);
        }
        List<String> out = new ArrayList<>();
        for (List<OrderLine> lines : groups.values()) {
            String text = toStandardText(batch, lines);
            if (StringUtils.hasText(text)) {
                out.add(text);
            }
        }
        return out;
    }

    private static String toStandardText(OrderBatch batch, List<OrderLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        OrderLine first = lines.get(0);
        if (StringUtils.hasText(first.getSenderName()) || StringUtils.hasText(first.getSenderMobile())) {
            sb.append("发件人：").append(nullToEmpty(first.getSenderName()))
                    .append(nullToEmpty(first.getSenderMobile())).append('\n');
        }
        String lastReceiver = null;
        int idx = 0;
        for (OrderLine line : lines) {
            String receiverKey = nullToEmpty(line.getReceiverName()) + "|" + nullToEmpty(line.getReceiverMobile())
                    + "|" + nullToEmpty(line.getRawAddress());
            if (!receiverKey.equals(lastReceiver)) {
                idx++;
                sb.append("收件人").append(idx).append("：")
                        .append(nullToEmpty(line.getReceiverName()))
                        .append(nullToEmpty(line.getReceiverMobile())).append('\n');
                sb.append("地址：").append(nullToEmpty(line.getRawAddress())).append('\n');
                sb.append("产品：\n");
                lastReceiver = receiverKey;
            }
            sb.append(nullToEmpty(line.getProductName())).append(' ')
                    .append(qty(line.getQuantity())).append("件\n");
            if (StringUtils.hasText(line.getRemark())) {
                sb.append("备注：").append(line.getRemark().trim()).append('\n');
            }
        }
        if (StringUtils.hasText(batch.getFooterRemark())) {
            sb.append("备注：").append(batch.getFooterRemark().trim()).append('\n');
        }
        if (StringUtils.hasText(batch.getPayTime())) {
            sb.append("款已付：").append(batch.getPayTime()).append('\n');
        }
        if (StringUtils.hasText(batch.getMemberMobile()) || StringUtils.hasText(batch.getMemberName())) {
            sb.append("积分到：").append(nullToEmpty(batch.getMemberName()))
                    .append(nullToEmpty(batch.getMemberMobile())).append('\n');
        }
        if (StringUtils.hasText(batch.getSalesperson())) {
            sb.append("营业员：").append(batch.getSalesperson()).append('\n');
        }
        return sb.toString().trim();
    }

    private static String qty(BigDecimal q) {
        if (q == null) {
            return "1";
        }
        return q.stripTrailingZeros().toPlainString();
    }

    private static void promoteSinglePhoneColumn(Map<String, Integer> col) {
        if (!col.containsKey("sender") && col.containsKey("senderMobile") && !col.containsKey("receiverMobile")) {
            col.put("receiverMobile", col.remove("senderMobile"));
        }
    }

    private String[] senderAboveHeader(Sheet sheet, int headerIdx) {
        String name = "";
        String phone = "";
        for (int i = 0; i < headerIdx; i++) {
            Row row = sheet.getRow(i);
            if (row == null) {
                continue;
            }
            boolean labeled = false;
            for (Cell cell : row) {
                String value = formatter.formatCellValue(cell).trim();
                if (!StringUtils.hasText(value)) {
                    continue;
                }
                if (value.contains("寄件人") || value.contains("发件人") || value.contains("发货人")) {
                    labeled = true;
                    String rest = value.replace("寄件人", "").replace("发件人", "").replace("发货人", "")
                            .replace("：", "").replace(":", "").trim();
                    String[] nm = OrderAddressEngine.splitNameMobile(rest);
                    if (StringUtils.hasText(nm[0])) {
                        name = nm[0];
                    }
                    if (phoneOk(nm[1])) {
                        phone = nm[1];
                    }
                } else if (labeled) {
                    String[] nm = OrderAddressEngine.splitNameMobile(value);
                    if (StringUtils.hasText(nm[0])) {
                        name = nm[0];
                    }
                    if (phoneOk(nm[1])) {
                        phone = nm[1];
                    }
                }
            }
        }
        return new String[]{name, phone};
    }

    private String headerText(Sheet sheet, int headerIdx, Integer col) {
        if (col == null || col < 0) {
            return "";
        }
        return cell(sheet.getRow(headerIdx), col);
    }

    static boolean defaultProductHeader(String value) {
        if (!StringUtils.hasText(value)) {
            return false;
        }
        String v = value.replace(" ", "");
        if (v.contains("单价") || v.contains("金额") || v.contains("份数") || v.contains("数量")
                || v.contains("客户") || v.contains("备注") || v.contains("名称") || v.contains("电话")) {
            return false;
        }
        return v.contains("羊") || v.contains("牛") || v.contains("礼盒") || v.contains("礼品");
    }

    private static String quantityInRemark(String remark) {
        if (!StringUtils.hasText(remark)) {
            return "";
        }
        String text = remark.trim();
        if (!text.matches("\\d+(?:\\.\\d+)?\\s*[件只]")) {
            return "";
        }
        return text.replaceAll("[件只\\s]", "");
    }

    private static boolean phoneOk(String value) {
        if (!StringUtils.hasText(value)) {
            return false;
        }
        return value.replaceAll("\\D", "").length() >= 7;
    }

    private String cell(Row row, Integer idx) {
        if (row == null || idx == null || idx < 0) {
            return "";
        }
        Cell cell = row.getCell(idx);
        return cell == null ? "" : formatter.formatCellValue(cell).trim();
    }

    private static BigDecimal decimal(String text) {
        if (!StringUtils.hasText(text)) {
            return BigDecimal.ONE;
        }
        try {
            return new BigDecimal(text.replace(",", "").replace("件", "").replace("只", "").trim());
        } catch (Exception ex) {
            return BigDecimal.ONE;
        }
    }

    private static String docx(byte[] bytes) throws Exception {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes));
             XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
            return extractor.getText();
        }
    }

    private static String doc(byte[] bytes) throws Exception {
        if (bytes.length >= 2 && bytes[0] == 'P' && bytes[1] == 'K') {
            return docx(bytes);
        }
        try (HWPFDocument doc = new HWPFDocument(new ByteArrayInputStream(bytes));
             WordExtractor extractor = new WordExtractor(doc)) {
            return extractor.getText();
        }
    }

    private static String pdf(byte[] bytes) throws Exception {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(doc);
        }
    }

    private static String decodeText(byte[] bytes) {
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        if (utf8.indexOf('\uFFFD') < 0) {
            return utf8;
        }
        return new String(bytes, Charset.forName("GBK"));
    }

    private static boolean isExcel(String ext, byte[] bytes) {
        if ("xlsx".equals(ext) || "xls".equals(ext) || "xlsm".equals(ext) || "et".equals(ext)) {
            return true;
        }
        return bytes.length >= 2 && ((bytes[0] == 'P' && bytes[1] == 'K')
                || ((bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF));
    }

    private static String extension(String name) {
        if (!StringUtils.hasText(name)) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String first(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim() : (fallback == null ? "" : fallback);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
