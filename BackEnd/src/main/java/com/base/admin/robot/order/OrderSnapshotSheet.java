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
    /** 单元门号从这里起到地址末尾，整段保留。号楼要排在号前面，避免把「5号楼」切成「5号」。 */
    private static final Pattern DOOR_START = Pattern.compile(
            "(?:\\d+号楼|\\d+栋|\\d+幢|\\d+座|[一二三四五六七八九十百零\\d]+单元|\\d+室|\\d+号(?!院|楼))");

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

    /**
     * 省、市、区完整保留，后面的单元门号也完整保留。中间的路名、小区换成 **。
     */
    static String briefAddress(OrderLine line) {
        String detail = firstNonBlank(line.getDetailAddress(), line.getRawAddress(), line.getFullAddress())
                .replaceAll("\\s+", "");
        String region = joinRegion(safe(line.getProvince()), safe(line.getCity()), safe(line.getDistrict()));
        if (!StringUtils.hasText(region)) {
            region = leadingRegion(detail);
        }
        String body = detail;
        if (StringUtils.hasText(region) && body.startsWith(region)) {
            body = body.substring(region.length());
        } else {
            String parsed = leadingRegion(body);
            if (StringUtils.hasText(parsed) && body.startsWith(parsed)) {
                if (!StringUtils.hasText(region)) {
                    region = parsed;
                }
                body = body.substring(parsed.length());
            }
        }
        int doorAt = doorStart(body);
        String door = doorAt >= 0 ? body.substring(doorAt) : "";
        String middle = doorAt >= 0 ? body.substring(0, doorAt) : body;
        if (StringUtils.hasText(middle)) {
            return region + "**" + door;
        }
        return region + door;
    }

    static String joinRegion(String province, String city, String district) {
        StringBuilder sb = new StringBuilder();
        appendIfMissing(sb, province);
        appendIfMissing(sb, city);
        appendIfMissing(sb, district);
        return sb.toString();
    }

    private static void appendIfMissing(StringBuilder sb, String part) {
        if (!StringUtils.hasText(part)) {
            return;
        }
        String text = part.trim();
        if (sb.indexOf(text) < 0) {
            sb.append(text);
        }
    }

    /** 从原文开头取出省 / 市 / 区，不含后面的路和小区。 */
    static String leadingRegion(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        String s = text.replaceAll("\\s+", "");
        int i = consumeEnding(s, 0, "特别行政区", "自治区", "省");
        if (i == 0) {
            for (String city : List.of("北京市", "上海市", "天津市", "重庆市")) {
                if (s.startsWith(city)) {
                    i = city.length();
                    break;
                }
            }
        }
        int cityEnd = consumeEnding(s, i, "自治州", "地区", "市", "盟");
        if (cityEnd > i && cityEnd - i <= 16) {
            i = cityEnd;
        }
        int districtEnd = consumeEnding(s, i, "区", "县", "旗");
        if (districtEnd > i && districtEnd - i <= 12) {
            i = districtEnd;
        }
        return s.substring(0, i);
    }

    private static int consumeEnding(String text, int from, String... suffixes) {
        int limit = Math.min(text.length(), from + 20);
        int best = -1;
        for (String suffix : suffixes) {
            int search = from;
            while (search < limit) {
                int at = text.indexOf(suffix, search);
                if (at < 0 || at + suffix.length() > limit) {
                    break;
                }
                if ("区".equals(suffix) && at > from && text.charAt(at - 1) == '小') {
                    search = at + suffix.length();
                    continue;
                }
                int end = at + suffix.length();
                if (end > best) {
                    best = end;
                }
                break;
            }
        }
        return best < 0 ? from : best;
    }

    static int doorStart(String body) {
        if (!StringUtils.hasText(body)) {
            return -1;
        }
        Matcher m = DOOR_START.matcher(body);
        return m.find() ? m.start() : -1;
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
