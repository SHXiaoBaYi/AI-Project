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
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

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
        String payTime = StringUtils.hasText(batch.getPayTime())
                ? normalizePayTime(batch.getPayTime())
                : LocalDateTime.now().format(PAY_FMT);
        String day = LocalDateTime.now().format(DAY);
        int seq = 1;
        int ok = 0;
        int fail = 0;
        List<String> details = new ArrayList<>();
        for (OrderLine line : batch.getLines()) {
            if (!line.importable()) {
                continue;
            }
            String prefix = productClassifier.isColdFresh(line) ? "XLTSF" : "XLTB";
            String tradeNo = StringUtils.hasText(line.getTradeNo())
                    ? line.getTradeNo().trim()
                    : prefix + day + String.format("%04d", seq++);
            seq++;
            try {
                Map<String, Object> body = buildOrderBody(shopId, tradeNo, batch, line, payTime);
                DebaoPopClient.OrderSaveResult r = debaoPopClient.saveOrder(stored, body);
                if (r.success()) {
                    ok++;
                    details.add("✓ " + tradeNo + " " + nullToEmpty(line.getReceiverName())
                            + (StringUtils.hasText(r.orderNo()) ? (" → " + r.orderNo()) : ""));
                } else {
                    fail++;
                    details.add("✗ " + tradeNo + " " + nullToEmpty(line.getReceiverName())
                            + "：" + nullToEmpty(r.message()));
                }
            } catch (Exception ex) {
                fail++;
                details.add("✗ " + tradeNo + " " + nullToEmpty(line.getReceiverName())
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

    private Map<String, Object> buildOrderBody(Long shopId, String tradeNo, OrderBatch batch,
                                              OrderLine line, String payTime) {
        BigDecimal qty = line.getQuantity() == null ? BigDecimal.ONE : line.getQuantity();
        BigDecimal price = line.getUnitPrice();
        if (price == null && line.getAmount() != null && qty.compareTo(BigDecimal.ZERO) > 0) {
            price = line.getAmount().divide(qty, 2, RoundingMode.HALF_UP);
        }
        if (price == null) {
            price = BigDecimal.ZERO;
        }
        BigDecimal payAmount = line.getAmount();
        if (payAmount == null) {
            payAmount = price.multiply(qty);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("shopId", shopId);
        body.put("tradeNo", tradeNo);
        body.put("platformTradeStatus", "02");
        body.put("platformRefundStatus", "0");
        body.put("orderTypeCode", "3");
        body.put("postAmount", BigDecimal.ZERO);
        body.put("payAmount", payAmount);
        body.put("receiverProvince", nullToEmpty(line.getProvince()));
        body.put("receiverCity", nullToEmpty(line.getCity()));
        body.put("receiverDistrict", nullToEmpty(line.getDistrict()));
        body.put("receiverAddress", StringUtils.hasText(line.getDetailAddress())
                ? line.getDetailAddress()
                : (StringUtils.hasText(line.getFullAddress()) ? line.getFullAddress() : line.getRawAddress()));
        body.put("receiverName", nullToEmpty(line.getReceiverName()));
        body.put("receiverMobile", nullToEmpty(line.getReceiverMobile()));
        body.put("receiverPhone", nullToEmpty(line.getReceiverMobile()));
        body.put("sendMobile", firstNonBlank(line.getSenderMobile(), "4000005181"));
        body.put("sendName", nullToEmpty(line.getSenderName()));
        body.put("payTime", payTime);
        body.put("buyerNick", firstNonBlank(batch.getMemberMobile(), line.getSenderMobile()));
        body.put("sellerMessage", nullToEmpty(line.getRemark()));
        if (StringUtils.hasText(batch.getSalesperson())) {
            body.put("salesperson", batch.getSalesperson());
        }

        Map<String, Object> goods = new LinkedHashMap<>();
        String code = nullToEmpty(line.getGoodsCode());
        String goodsName = StringUtils.hasText(line.getProductName()) ? line.getProductName().trim() : code;
        goods.put("platformGoodsCode", code);
        goods.put("platformGoodsName", goodsName);
        goods.put("goodsPlatformCode", code);
        goods.put("quantity", qty);
        goods.put("price", price);
        goods.put("realPrice", price);
        if (StringUtils.hasText(line.getGoodsSpec())) {
            goods.put("platformGoodsSpecs", line.getGoodsSpec());
        }
        goods.put("payAmount", payAmount);
        goods.put("platformRefundStatus", "0");
        body.put("ordersGoods", List.of(goods));
        body.put("payDate", payTime);
        Map<String, Object> pay = new LinkedHashMap<>();
        pay.put("payTypeCode", "3");
        pay.put("payTime", payTime);
        body.put("ordersPay", List.of(pay));
        return body;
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
        String s = raw.replace("：", ":").trim();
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
