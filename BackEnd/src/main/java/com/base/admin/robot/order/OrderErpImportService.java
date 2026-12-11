package com.base.admin.robot.order;

import com.base.admin.service.DebaoAppService;
import com.base.admin.service.DebaoPopClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 将确认后的发货单（可导入行）写入企得宝 {@code foonsu.erp.orders.save}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderErpImportService {

    private static final DateTimeFormatter PAY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final OrderImportService orderImportService;
    private final DebaoAppService debaoAppService;
    private final DebaoPopClient debaoPopClient;
    private final OrderImportProperties properties;
    private final OrderProductClassifier productClassifier;
    private final OrderErpFileStore erpFileStore;
    private final OrderErpSheetParser erpSheetParser;
    private final OrderGroupFilePullService groupFilePullService;
    private final OrderAddressEngine addressEngine;

    public record Preview(OrderBatch batch, int importable, int missingCode, Long shopId, String summary,
                          boolean alreadyImported) {
    }

    private record LoadedErp(OrderBatch batch, String error, boolean alreadyImported) {
    }

    /** 按本群最近一次生成的 ERP 精品表、冷鲜顺丰表取导入数据；群文件里若有更新后的同名表则优先用群文件。 */
    LoadedErp loadCheckedErpFiles(String openConversationId) throws Exception {
        OrderErpFileStore.StoredErpFiles stored = erpFileStore.load(openConversationId);
        if (stored == null || ((stored.boutique() == null || stored.boutique().length == 0)
                && (stored.cold() == null || stored.cold().length == 0))) {
            return new LoadedErp(new OrderBatch(),
                    "还没有可导入的 ERP 表。请先 @我 发送「生成发货单」，核对发货单后，再 @我 发送「已核对发货单」。",
                    false);
        }
        if (stored.imported()) {
            return new LoadedErp(new OrderBatch(),
                    "这一批发货单对应的 ERP 表已经写入企得宝。如需重新导入，请先重新生成发货单。",
                    true);
        }
        byte[] boutique = stored.boutique();
        byte[] cold = stored.cold();
        if (groupFilePullService != null) {
            OrderGroupFilePullService.LatestErpFiles latest =
                    groupFilePullService.latestErpFiles(openConversationId, stored.generatedAt());
            if (latest != null && latest.boutique() != null && latest.boutique().length > 0) {
                boutique = latest.boutique();
            }
            if (latest != null && latest.cold() != null && latest.cold().length > 0) {
                cold = latest.cold();
            }
        }
        OrderErpSheetParser.ParsedErp parsed = erpSheetParser.parse(boutique, cold);
        OrderBatch batch = parsed.batch();
        if (addressEngine != null) {
            addressEngine.enrichAll(batch);
        }
        return new LoadedErp(batch, null, false);
    }

    public record ImportResult(int success, int failed, List<String> details, String summary) {
    }

    public Preview previewForGroup(String openConversationId) throws Exception {
        LoadedErp loaded = loadCheckedErpFiles(openConversationId);
        if (loaded.error() != null) {
            return new Preview(new OrderBatch(), 0, 0, resolveShopId(), loaded.error(), loaded.alreadyImported());
        }
        OrderBatch batch = loaded.batch();
        int importable = 0;
        int missingCode = 0;
        for (OrderLine line : batch.getLines()) {
            if (!line.importable()) {
                continue;
            }
            importable++;
            if (!StringUtils.hasText(line.getGoodsCode())) {
                missingCode++;
            }
        }
        Long shopId = resolveShopId();
        StringBuilder sb = new StringBuilder();
        sb.append("### 导入 ERP 预览\n\n");
        sb.append("- 来源：ERP-精品门店订单导入表格.xls、ERP-冷鲜顺丰导入表格.xls\n");
        sb.append("- 表内总行：").append(batch.getLines().size()).append("\n");
        sb.append("- 可导入行（地址 OK/FIXED）：").append(importable).append("\n");
        sb.append("- 缺商品编码：").append(missingCode).append("\n");
        sb.append("- 店铺 shopId：").append(shopId == null ? "未配置" : shopId).append("\n");
        sb.append("\n将按上述 ERP 表中的数据写入企得宝。\n");
        if (shopId == null) {
            sb.append("\n**未能取得企得宝店铺**：")
                    .append(StringUtils.hasText(shopLookupError) ? shopLookupError : "店铺查询没有返回可用店铺")
                    .append("\n");
        }
        if (missingCode > 0) {
            sb.append("\n**有行缺少商品编码**，企得宝可能拒单；请先在发货单/ERP 表补编码后再导入。\n");
        }
        sb.append("\n发货单已核对、可以写入时，请 @我 发送：**已核对发货单**\n取消请回复：取消\n");
        return new Preview(batch, importable, missingCode, shopId, sb.toString(), false);
    }

    public ImportResult importCheckedFiles(String openConversationId) throws Exception {
        LoadedErp loaded = loadCheckedErpFiles(openConversationId);
        if (loaded.error() != null) {
            return new ImportResult(0, 0, List.of(), loaded.error());
        }
        ImportResult result = importBatch(loaded.batch());
        if (result.failed() == 0 && result.success() > 0) {
            erpFileStore.markImported(openConversationId);
        }
        return result;
    }

    public ImportResult importBatch(OrderBatch batch) {
        DebaoAppService.Stored stored = debaoAppService.requireStored();
        Long shopId = resolveShopId(stored);
        if (shopId == null) {
            return new ImportResult(0, 0, List.of(),
                    StringUtils.hasText(shopLookupError) ? shopLookupError : "未能从企得宝取得店铺，无法导入。");
        }
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS"));
        int seq = 1;
        int ok = 0;
        int fail = 0;
        List<String> details = new ArrayList<>();
        Map<String, List<OrderLine>> groups = new LinkedHashMap<>();
        for (OrderLine line : batch.getLines()) {
            if (!line.importable()) {
                continue;
            }
            String prefix = productClassifier.isColdFresh(line) ? "XLTSF" : "XLTB";
            String tradeNo = StringUtils.hasText(line.getTradeNo())
                    ? line.getTradeNo().trim()
                    : prefix + stamp + String.format("%03d", seq);
            seq++;
            line.setTradeNo(tradeNo);
            groups.computeIfAbsent(tradeNo, k -> new ArrayList<>()).add(line);
        }
        int uniqueSeq = 1;
        Map<String, List<OrderLine>> uniqueGroups = new LinkedHashMap<>();
        for (Map.Entry<String, List<OrderLine>> entry : groups.entrySet()) {
            String tradeNo = entry.getKey();
            List<OrderLine> lines = entry.getValue();
            // 旧表按「日期 + 当日序号」编号，同一天再次导入会撞上已写入的交易单号，企得宝会当作成功但不新增订单。
            if (tradeNo.matches("(XLTB|XLTSF)\\d{12}")) {
                String prefix = tradeNo.startsWith("XLTSF") ? "XLTSF" : "XLTB";
                tradeNo = prefix + stamp + String.format("%03d", uniqueSeq);
            }
            uniqueSeq++;
            uniqueGroups.computeIfAbsent(tradeNo, k -> new ArrayList<>()).addAll(lines);
            for (OrderLine line : lines) {
                line.setTradeNo(tradeNo);
            }
        }
        for (Map.Entry<String, List<OrderLine>> entry : uniqueGroups.entrySet()) {
            String tradeNo = entry.getKey();
            List<OrderLine> lines = entry.getValue();
            OrderLine head = lines.get(0);
            try {
                String missing = missingRequired(head, lines);
                if (StringUtils.hasText(missing)) {
                    fail++;
                    details.add("✗ " + tradeNo + " " + nullToEmpty(head.getReceiverName()) + "：" + missing);
                    continue;
                }
                Map<String, Object> body = buildOrderBody(shopId, tradeNo, batch, lines);
                DebaoPopClient.OrderSaveResult r = debaoPopClient.saveOrder(stored, body);
                if (r.success()) {
                    ok++;
                    details.add("✓ " + tradeNo + " " + nullToEmpty(head.getReceiverName())
                            + (StringUtils.hasText(r.orderNo()) ? (" → " + r.orderNo()) : ""));
                } else {
                    fail++;
                    details.add("✗ " + tradeNo + " " + nullToEmpty(head.getReceiverName())
                            + "：" + nullToEmpty(r.message()));
                }
            } catch (Exception ex) {
                fail++;
                details.add("✗ " + tradeNo + " " + nullToEmpty(head.getReceiverName())
                        + "：" + (ex.getMessage() == null ? "失败" : ex.getMessage()));
                log.warn("orders.save failed tradeNo={}: {}", tradeNo, ex.getMessage());
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("### 导入 ERP 结果\n\n");
        sb.append("- 成功：").append(ok).append("\n");
        sb.append("- 失败：").append(fail).append("\n");
        sb.append("\n说明：上传成功后仍需店铺自动下单或在企得宝审核页拉单；本接口不替代 ERP 内审单推仓。\n");
        if (!details.isEmpty()) {
            sb.append("\n明细：\n");
            int shown = 0;
            for (String d : details) {
                sb.append("- ").append(d).append("\n");
                if (++shown >= 30) {
                    sb.append("- …其余省略\n");
                    break;
                }
            }
        }
        return new ImportResult(ok, fail, details, sb.toString());
    }

    private static String missingRequired(OrderLine head, List<OrderLine> lines) {
        List<String> missing = new ArrayList<>();
        if (!StringUtils.hasText(head.getReceiverName())) {
            missing.add("收件人名称");
        }
        if (!StringUtils.hasText(head.getReceiverMobile()) && !StringUtils.hasText(head.getReceiverPhone())) {
            missing.add("收件人手机或电话");
        }
        if (!StringUtils.hasText(head.getProvince())) {
            missing.add("收件人省份");
        }
        if (!StringUtils.hasText(head.getCity())) {
            missing.add("收件人城市");
        }
        if (!StringUtils.hasText(head.getDistrict())) {
            missing.add("收件人区/县");
        }
        if (!StringUtils.hasText(head.getDetailAddress()) && !StringUtils.hasText(head.getFullAddress())
                && !StringUtils.hasText(head.getRawAddress())) {
            missing.add("收件人地址");
        }
        for (OrderLine line : lines) {
            if (!StringUtils.hasText(line.getGoodsCode())) {
                missing.add("商品编码");
            }
            if (!StringUtils.hasText(line.getProductName()) && !StringUtils.hasText(line.getGoodsCode())) {
                missing.add("商品名称");
            }
        }
        return missing.isEmpty() ? "" : "缺少必填：" + String.join("、", missing);
    }

    private Map<String, Object> buildOrderBody(Long shopId, String tradeNo, OrderBatch batch, List<OrderLine> lines) {
        OrderLine head = lines.get(0);
        String payTime = normalizePayTime(firstNonBlank(head.getPayTime(), batch.getPayTime()));
        String payType = payTypeCode(head.getPayMethod());
        BigDecimal postAmount = BigDecimal.ZERO;
        BigDecimal payAmount = BigDecimal.ZERO;
        List<Map<String, Object>> goodsList = new ArrayList<>();
        int detailNo = 1;
        for (OrderLine line : lines) {
            BigDecimal qty = line.getQuantity() == null ? BigDecimal.ONE : line.getQuantity();
            BigDecimal realPrice = line.getUnitPrice();
            if (realPrice == null && line.getAmount() != null && qty.compareTo(BigDecimal.ZERO) > 0) {
                realPrice = line.getAmount().divide(qty, 2, RoundingMode.HALF_UP);
            }
            if (realPrice == null) {
                realPrice = BigDecimal.ZERO;
            }
            BigDecimal linePay = line.getAmount();
            if (linePay == null) {
                linePay = realPrice.multiply(qty);
            }
            BigDecimal freight = line.getFreight() == null ? BigDecimal.ZERO : line.getFreight();
            postAmount = postAmount.add(freight);
            payAmount = payAmount.add(linePay);

            Map<String, Object> goods = new LinkedHashMap<>();
            String code = nullToEmpty(line.getGoodsCode());
            String goodsName = StringUtils.hasText(line.getProductName()) ? line.getProductName().trim() : code;
            goods.put("platformGoodsCode", code);
            goods.put("platformGoodsName", goodsName);
            goods.put("goodsPlatformCode", code);
            goods.put("quantity", qty);
            goods.put("price", realPrice);
            goods.put("realPrice", realPrice);
            if (StringUtils.hasText(line.getGoodsSpec())) {
                goods.put("platformGoodsSpecs", line.getGoodsSpec());
            }
            goods.put("platformRefundStatus", "0");
            goods.put("payAmount", linePay);
            goods.put("orderAmount", realPrice.multiply(qty));
            goods.put("postAmount", freight);
            goods.put("externalDetailNo", tradeNo + "-" + detailNo++);
            goodsList.add(goods);
        }

        String mobile = nullToEmpty(head.getReceiverMobile());
        String phone = firstNonBlank(head.getReceiverPhone(), mobile);
        if (!StringUtils.hasText(mobile)) {
            mobile = phone;
        }
        String address = StringUtils.hasText(head.getDetailAddress())
                ? head.getDetailAddress()
                : (StringUtils.hasText(head.getFullAddress()) ? head.getFullAddress() : head.getRawAddress());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("shopId", shopId);
        body.put("tradeNo", tradeNo);
        body.put("platformTradeStatus", "02");
        body.put("platformRefundStatus", "0");
        body.put("orderTypeCode", "5".equals(payType) ? "1" : ("3".equals(payType) ? "3" : "2"));
        body.put("postAmount", postAmount);
        body.put("payAmount", payAmount);
        body.put("receiverProvince", nullToEmpty(head.getProvince()));
        body.put("receiverCity", nullToEmpty(head.getCity()));
        body.put("receiverDistrict", nullToEmpty(head.getDistrict()));
        body.put("receiverAddress", nullToEmpty(address));
        body.put("receiverName", nullToEmpty(head.getReceiverName()));
        body.put("receiverMobile", mobile);
        body.put("receiverPhone", phone);
        body.put("sendName", firstNonBlank(head.getMemberName(), head.getSenderName()));
        body.put("sendMobile", firstNonBlank(head.getSenderMobile(), "4000005181"));
        body.put("ordersGoods", goodsList);
        body.put("buyerNick", firstNonBlank(head.getBuyerNick(), batch.getMemberMobile()));
        body.put("sellerMessage", sellerMessage(head, batch));
        if (StringUtils.hasText(head.getMemberName()) || StringUtils.hasText(batch.getMemberName())) {
            body.put("vipName", firstNonBlank(head.getMemberName(), batch.getMemberName()));
        }
        if (StringUtils.hasText(head.getBuyerNick())) {
            body.put("vipNo", head.getBuyerNick());
        }
        body.put("payDate", payTime);
        body.put("presellType", "0");
        body.put("orderMark", "0");
        body.put("markLevel", "0");

        Map<String, Object> pay = new LinkedHashMap<>();
        pay.put("payTypeCode", payType);
        pay.put("payTime", payTime);
        pay.put("payNo", tradeNo);
        body.put("ordersPay", List.of(pay));

        Map<String, Object> invoice = invoiceOf(head);
        if (invoice != null) {
            body.put("ordersInvoice", List.of(invoice));
        }
        return body;
    }

    private static String sellerMessage(OrderLine line, OrderBatch batch) {
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(line.getRemark())) {
            sb.append(line.getRemark().trim());
        }
        if (StringUtils.hasText(line.getSystemRemark())) {
            if (!sb.isEmpty()) {
                sb.append("；");
            }
            sb.append(line.getSystemRemark().trim());
        }
        String salesperson = firstNonBlank(line.getSalesperson(), batch.getSalesperson());
        if (StringUtils.hasText(salesperson)) {
            if (!sb.isEmpty()) {
                sb.append("；");
            }
            sb.append("营业员：").append(salesperson.trim());
        }
        return sb.toString();
    }

    private static String payTypeCode(String method) {
        String s = method == null ? "" : method.replaceAll("\\s+", "");
        if (s.contains("支付宝")) {
            return "1";
        }
        if (s.contains("微信")) {
            return "2";
        }
        if (s.contains("在线")) {
            return "4";
        }
        if (s.contains("代收") || s.contains("货到付款")) {
            return "5";
        }
        return "3";
    }

    private static Map<String, Object> invoiceOf(OrderLine line) {
        if (!StringUtils.hasText(line.getInvoiceType()) && !StringUtils.hasText(line.getInvoiceKind())
                && !StringUtils.hasText(line.getInvoiceTitle())) {
            return null;
        }
        Map<String, Object> invoice = new LinkedHashMap<>();
        invoice.put("invoiceKind", invoiceKindCode(line.getInvoiceKind(), line.getInvoiceType()));
        invoice.put("invoiceTitleKind", invoiceTitleKindCode(line.getInvoiceTitleType(), line.getTaxpayerNumber()));
        invoice.put("invoiceTitleType", invoiceTitleTypeCode(line.getInvoiceType()));
        if (StringUtils.hasText(line.getInvoiceTitle())) {
            invoice.put("invoiceTitle", line.getInvoiceTitle());
        }
        if (StringUtils.hasText(line.getTaxpayerNumber())) {
            invoice.put("taxpayerNumber", line.getTaxpayerNumber());
        }
        if (line.getInvoiceAmount() != null) {
            invoice.put("invoiceAmount", line.getInvoiceAmount());
        }
        return invoice;
    }

    private static String invoiceKindCode(String kind, String type) {
        String s = (kind == null ? "" : kind) + (type == null ? "" : type);
        if (s.contains("专用") || "1".equals(kind)) {
            return "1";
        }
        return "2";
    }

    private static String invoiceTitleKindCode(String titleType, String taxNo) {
        String s = titleType == null ? "" : titleType;
        if (s.contains("企业") || "2".equals(s) || StringUtils.hasText(taxNo)) {
            return "2";
        }
        return "1";
    }

    private static String invoiceTitleTypeCode(String type) {
        String s = type == null ? "" : type;
        if (s.contains("纸质") || "1".equals(s)) {
            return "1";
        }
        return "2";
    }

    private volatile Long cachedShopId;
    private volatile String shopLookupError = "";

    private Long resolveShopId() {
        return resolveShopId(null);
    }

    private Long resolveShopId(DebaoAppService.Stored stored) {
        shopLookupError = "";
        if (properties.getDebaoShopId() != null && properties.getDebaoShopId() > 0) {
            return properties.getDebaoShopId();
        }
        DebaoAppService.Stored s = stored;
        if (s == null) {
            try {
                s = debaoAppService.requireStored();
            } catch (Exception ex) {
                shopLookupError = ex.getMessage() == null ? "企得宝凭证不可用" : ex.getMessage();
                return null;
            }
        }
        if (s.shopId() != null && s.shopId() > 0) {
            return s.shopId();
        }
        if (cachedShopId != null && cachedShopId > 0) {
            return cachedShopId;
        }
        try {
            List<DebaoPopClient.ShopInfo> shops = debaoPopClient.listShops(s);
            DebaoPopClient.ShopInfo picked = pickShop(shops);
            if (picked == null) {
                shopLookupError = "企得宝店铺查询没有返回可用店铺";
                return null;
            }
            cachedShopId = picked.shopId();
            log.info("debao shopId fallback shopId={} name={}", picked.shopId(), picked.shopName());
            return cachedShopId;
        } catch (Exception ex) {
            shopLookupError = "企得宝店铺查询失败：" + (ex.getMessage() == null ? "未知错误" : ex.getMessage());
            log.warn("list debao shops failed: {}", ex.getMessage());
            return null;
        }
    }

    /** 未配置 shopId 时，优先取启用中的店铺，否则取列表中的第一家。 */
    static DebaoPopClient.ShopInfo pickShop(List<DebaoPopClient.ShopInfo> shops) {
        if (shops == null || shops.isEmpty()) {
            return null;
        }
        for (DebaoPopClient.ShopInfo shop : shops) {
            if (shop != null && shop.shopId() > 0 && shop.enabled()) {
                return shop;
            }
        }
        for (DebaoPopClient.ShopInfo shop : shops) {
            if (shop != null && shop.shopId() > 0) {
                return shop;
            }
        }
        return null;
    }

    private static String normalizePayTime(String raw) {
        if (!StringUtils.hasText(raw)) {
            return LocalDateTime.now().format(PAY_FMT);
        }
        String s = raw.replace("：", ":").trim();
        if (s.matches("\\d{1,2}:\\d{2}(/\\d{1,2}:\\d{2})?")) {
            String first = s.split("/")[0].trim();
            return LocalDateTime.now().toLocalDate() + " " + (first.length() == 4 ? "0" + first : first) + ":00";
        }
        if (s.matches("\\d{4}-\\d{1,2}-\\d{1,2} \\d{1,2}:\\d{2}")) {
            return s + ":00";
        }
        if (s.matches("\\d{4}-\\d{1,2}-\\d{1,2}")) {
            return s + " 00:00:00";
        }
        return s;
    }

    private static String firstNonBlank(String a, String b) {
        if (StringUtils.hasText(a)) {
            return a.trim();
        }
        return b == null ? "" : b.trim();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
