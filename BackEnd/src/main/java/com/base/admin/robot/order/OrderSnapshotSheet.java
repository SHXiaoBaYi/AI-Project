package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 订单快照：同收货人合并，手机/地址脱敏简写，货品*数量汇总。
 */
public class OrderSnapshotSheet {

    private static final Pattern MOBILE = Pattern.compile("(1\\d{10})");
    private static final Pattern DOOR = Pattern.compile(
            "(\\d+号楼[^\\s,，]*|\\d+栋[^\\s,，]*|[一二三四五六七八九十\\d]+单元[^\\s,，]*|\\d+室|\\d+号\\d*室?)");

    public record Row(int seq, String receiverName, String maskedMobile, String briefAddress, String goodsText,
                      int orderCount, BigDecimal pieceCount) {
    }

    private final String title;
    private final String periodLabel;
    private final List<Row> rows;
    private final int totalOrders;
    private final BigDecimal totalPieces;

    public OrderSnapshotSheet(String title, String periodLabel, List<Row> rows,
                              int totalOrders, BigDecimal totalPieces) {
        this.title = title;
        this.periodLabel = periodLabel;
        this.rows = rows;
        this.totalOrders = totalOrders;
        this.totalPieces = totalPieces;
    }

    public String title() {
        return title;
    }

    public String periodLabel() {
        return periodLabel;
    }

    public List<Row> rows() {
        return rows;
    }

    public int totalOrders() {
        return totalOrders;
    }

    public BigDecimal totalPieces() {
        return totalPieces;
    }

    public static OrderSnapshotSheet fromLines(List<OrderLine> lines, String bizDate, String periodCode) {
        Map<String, Acc> groups = new LinkedHashMap<>();
        if (lines != null) {
            for (OrderLine line : lines) {
                if (line == null) {
                    continue;
                }
                String name = safe(line.getReceiverName());
                String mobile = normalizeMobile(firstNonBlank(line.getReceiverMobile(), line.getReceiverPhone()));
                String key = name + "|" + mobile;
                Acc acc = groups.computeIfAbsent(key, k -> new Acc(name, mobile, briefAddress(line)));
                String product = safe(line.getProductName());
                if (!StringUtils.hasText(product)) {
                    product = "未命名商品";
                }
                BigDecimal q = line.getQuantity() == null ? BigDecimal.ONE : line.getQuantity();
                if (q.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }
                acc.goods.merge(product, q, BigDecimal::add);
                acc.pieceCount = acc.pieceCount.add(q);
            }
        }
        List<Row> rows = new ArrayList<>();
        int seq = 1;
        BigDecimal pieces = BigDecimal.ZERO;
        for (Acc acc : groups.values()) {
            rows.add(new Row(seq++, acc.name, maskMobile(acc.mobile), acc.address, formatGoods(acc.goods),
                    1, acc.pieceCount));
            pieces = pieces.add(acc.pieceCount);
        }
        String label = OrderProductSummarySheet.formatPeriodLabel(bizDate, periodCode);
        return new OrderSnapshotSheet("订单快照", label, rows, rows.size(), pieces);
    }

    static String maskMobile(String mobile) {
        String m = normalizeMobile(mobile);
        if (m.length() == 11) {
            return m.substring(0, 3) + "--------" + m.substring(7);
        }
        if (m.length() >= 7) {
            return m.substring(0, Math.min(3, m.length())) + "--------"
                    + m.substring(Math.max(0, m.length() - 4));
        }
        return m;
    }

    static String briefAddress(OrderLine line) {
        String province = safe(line.getProvince());
        String city = safe(line.getCity());
        String district = safe(line.getDistrict());
        String detail = firstNonBlank(line.getDetailAddress(), line.getRawAddress(), line.getFullAddress());
        String left = province;
        if (StringUtils.hasText(city) && !left.contains(city)) {
            left += city;
        }
        if (StringUtils.hasText(district) && !left.contains(district) && !city.contains(district)) {
            // 样表「上海市静安区」含区；「湖北省武汉市」不含区——区有时并入 left
            if (!StringUtils.hasText(city) || province.contains("市")) {
                left += district;
            }
        }
        if (!StringUtils.hasText(left) && StringUtils.hasText(detail)) {
            // 兜底：取地址前半段
            left = detail.length() > 12 ? detail.substring(0, 12) : detail;
        }
        String door = extractDoor(detail);
        if (!StringUtils.hasText(door) && StringUtils.hasText(detail)) {
            // 取末尾门牌片段
            String compact = detail.replaceAll("\\s+", "");
            door = compact.length() > 10 ? compact.substring(compact.length() - 10) : compact;
        }
        if (!StringUtils.hasText(left)) {
            return door;
        }
        if (!StringUtils.hasText(door)) {
            return left;
        }
        return left + "--------" + door;
    }

    static String extractDoor(String detail) {
        if (!StringUtils.hasText(detail)) {
            return "";
        }
        String text = detail.replaceAll("\\s+", "");
        Matcher m = DOOR.matcher(text);
        String last = "";
        while (m.find()) {
            last = m.group();
        }
        return last;
    }

    static String formatGoods(Map<String, BigDecimal> goods) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, BigDecimal> e : goods.entrySet()) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(e.getKey()).append('*').append(formatQty(e.getValue()));
        }
        return sb.toString();
    }

    static String formatQty(BigDecimal q) {
        if (q == null) {
            return "0";
        }
        BigDecimal stripped = q.stripTrailingZeros();
        if (stripped.scale() < 0) {
            stripped = stripped.setScale(0, RoundingMode.UNNECESSARY);
        }
        return stripped.toPlainString();
    }

    static String normalizeMobile(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        Matcher m = MOBILE.matcher(raw);
        if (m.find()) {
            return m.group(1);
        }
        return raw.replaceAll("\\D", "");
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (StringUtils.hasText(v)) {
                return v.trim();
            }
        }
        return "";
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static final class Acc {
        final String name;
        final String mobile;
        final String address;
        final Map<String, BigDecimal> goods = new LinkedHashMap<>();
        BigDecimal pieceCount = BigDecimal.ZERO;

        Acc(String name, String mobile, String address) {
            this.name = name;
            this.mobile = mobile;
            this.address = address;
        }
    }
}
