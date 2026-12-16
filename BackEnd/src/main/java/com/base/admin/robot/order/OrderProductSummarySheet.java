package com.base.admin.robot.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 产品维时段汇总表数据。
 */
public class OrderProductSummarySheet {

    public record Qty(BigDecimal systemQty, BigDecimal a4Qty, BigDecimal ticketQty) {
        public static Qty zero() {
            return new Qty(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        }

        public Qty add(OrderProductSummaryCatalog.Channel channel, BigDecimal qty) {
            BigDecimal q = qty == null ? BigDecimal.ZERO : qty;
            return switch (channel) {
                case SYSTEM -> new Qty(systemQty.add(q), a4Qty, ticketQty);
                case A4 -> new Qty(systemQty, a4Qty.add(q), ticketQty);
                case TICKET -> new Qty(systemQty, a4Qty, ticketQty.add(q));
            };
        }

        public BigDecimal total() {
            return systemQty.add(a4Qty).add(ticketQty);
        }

        public boolean blank() {
            return total().compareTo(BigDecimal.ZERO) == 0;
        }
    }

    public record Row(String displayName, OrderProductSummaryCatalog.Band band,
                      boolean nanjiangHighlight, Qty qty, boolean extra) {
    }

    private final String title;
    private final String periodLabel;
    private final String periodSubLabel;
    private final List<Row> rows;
    private final Qty grandTotal;

    public OrderProductSummarySheet(String title, String periodLabel, String periodSubLabel,
                                    List<Row> rows, Qty grandTotal) {
        this.title = title;
        this.periodLabel = periodLabel;
        this.periodSubLabel = periodSubLabel;
        this.rows = rows;
        this.grandTotal = grandTotal;
    }

    public String title() {
        return title;
    }

    public String periodLabel() {
        return periodLabel;
    }

    public String periodSubLabel() {
        return periodSubLabel;
    }

    public List<Row> rows() {
        return rows;
    }

    public Qty grandTotal() {
        return grandTotal;
    }

    public static OrderProductSummarySheet fromLines(List<OrderLine> lines, String bizDate, String periodCode) {
        return fromLines(lines, bizDate, periodCode, Map.of());
    }

    /**
     * 固定名单全部列出。订单品名能对上名单就计入该行；对不上的，本时段有数量才追加在后面。
     * standardNames 是企得宝当前商品名，只用来把写法不统一的品名归到名单或作为新增行的名称。
     */
    public static OrderProductSummarySheet fromLines(List<OrderLine> lines, String bizDate, String periodCode,
                                                    Map<String, String> standardNames) {
        Map<String, Qty> byDisplay = new LinkedHashMap<>();
        for (OrderProductSummaryCatalog.ProductDef def : OrderProductSummaryCatalog.rows()) {
            byDisplay.put(def.displayName(), Qty.zero());
        }
        Map<String, Qty> extras = new LinkedHashMap<>();
        if (lines != null) {
            for (OrderLine line : lines) {
                if (line == null) {
                    continue;
                }
                BigDecimal q = line.getQuantity() == null ? BigDecimal.ONE : line.getQuantity();
                if (q.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }
                OrderProductSummaryCatalog.Channel channel = OrderProductSummaryCatalog.detectChannel(line);
                String raw = line.getProductName() == null ? "" : line.getProductName().trim();
                String standard = standardNames == null ? "" : standardNames.getOrDefault(raw, "");
                if (standard == null) {
                    standard = "";
                }
                standard = standard.trim();
                OrderProductSummaryCatalog.ProductDef def = OrderProductSummaryCatalog.match(raw);
                if (def == null && !standard.isEmpty()) {
                    def = OrderProductSummaryCatalog.match(standard);
                }
                if (def != null) {
                    byDisplay.put(def.displayName(), byDisplay.get(def.displayName()).add(channel, q));
                } else {
                    String name = !standard.isEmpty() ? standard : (raw.isEmpty() ? "未命名商品" : raw);
                    extras.put(name, extras.getOrDefault(name, Qty.zero()).add(channel, q));
                }
            }
        }
        List<Row> rows = new ArrayList<>();
        Qty total = Qty.zero();
        for (OrderProductSummaryCatalog.ProductDef def : OrderProductSummaryCatalog.rows()) {
            Qty qty = byDisplay.getOrDefault(def.displayName(), Qty.zero());
            rows.add(new Row(def.displayName(), def.band(), def.nanjiangHighlight(), qty, false));
            total = addQty(total, qty);
        }
        for (Map.Entry<String, Qty> e : extras.entrySet()) {
            rows.add(new Row(e.getKey(), OrderProductSummaryCatalog.Band.OTHER, false, e.getValue(), true));
            total = addQty(total, e.getValue());
        }
        String label = formatPeriodLabel(bizDate, periodCode);
        String sub = periodSubLabel(periodCode);
        return new OrderProductSummarySheet("小巴依客服部", label, sub, rows, total);
    }

    /** 一天汇总（业务日 A+B）：periodCode 固定为 DAY；表头日期为业务日 D，子标题「全天」。 */
    public static OrderProductSummarySheet fromLinesDaily(List<OrderLine> lines, String bizDate) {
        return fromLines(lines, bizDate, "DAY");
    }

    /**
     * 报单行名用企得宝当前商品全称。catalogNames 里的商品全部列出，本段没有数量的也保留；
     * 对不上企得宝的订单品名追加在后面。
     */
    public static OrderProductSummarySheet fromDebaoNames(List<OrderLine> lines, String bizDate, String periodCode,
                                                          Map<String, String> standardNames) {
        return fromDebaoNames(lines, bizDate, periodCode, standardNames, List.of());
    }

    public static OrderProductSummarySheet fromDebaoNames(List<OrderLine> lines, String bizDate, String periodCode,
                                                          Map<String, String> standardNames,
                                                          List<String> catalogNames) {
        Map<String, Qty> byDisplay = new LinkedHashMap<>();
        if (catalogNames != null) {
            for (String catalogName : catalogNames) {
                if (catalogName == null || catalogName.isBlank()) {
                    continue;
                }
                byDisplay.putIfAbsent(catalogName.trim(), Qty.zero());
            }
        }
        Map<String, Qty> extras = new LinkedHashMap<>();
        if (lines != null) {
            for (OrderLine line : lines) {
                if (line == null) {
                    continue;
                }
                BigDecimal q = line.getQuantity() == null ? BigDecimal.ONE : line.getQuantity();
                if (q.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }
                OrderProductSummaryCatalog.Channel channel = OrderProductSummaryCatalog.detectChannel(line);
                String raw = line.getProductName() == null ? "" : line.getProductName().trim();
                String mapped = standardNames == null ? "" : standardNames.getOrDefault(raw, "");
                String name = mapped == null || mapped.isBlank()
                        ? (raw.isBlank() ? "未命名商品" : raw)
                        : mapped.trim();
                if (byDisplay.containsKey(name)) {
                    byDisplay.put(name, byDisplay.get(name).add(channel, q));
                } else if (catalogNames == null || catalogNames.isEmpty()) {
                    byDisplay.put(name, byDisplay.getOrDefault(name, Qty.zero()).add(channel, q));
                } else {
                    extras.put(name, extras.getOrDefault(name, Qty.zero()).add(channel, q));
                }
            }
        }
        List<Row> rows = new ArrayList<>();
        Qty total = Qty.zero();
        OrderProductSummaryCatalog.Band[] bands = {
                OrderProductSummaryCatalog.Band.BLUE,
                OrderProductSummaryCatalog.Band.ORANGE,
                OrderProductSummaryCatalog.Band.GREEN,
                OrderProductSummaryCatalog.Band.RED
        };
        int i = 0;
        for (Map.Entry<String, Qty> e : byDisplay.entrySet()) {
            OrderProductSummaryCatalog.Band band = bands[i % bands.length];
            boolean nanjiang = e.getKey().contains("南疆");
            rows.add(new Row(e.getKey(), band, nanjiang, e.getValue(), false));
            total = addQty(total, e.getValue());
            i++;
        }
        for (Map.Entry<String, Qty> e : extras.entrySet()) {
            OrderProductSummaryCatalog.Band band = bands[i % bands.length];
            boolean nanjiang = e.getKey().contains("南疆");
            rows.add(new Row(e.getKey(), band, nanjiang, e.getValue(), true));
            total = addQty(total, e.getValue());
            i++;
        }
        return new OrderProductSummarySheet("小巴依客服部", formatPeriodLabel(bizDate, periodCode),
                periodSubLabel(periodCode), rows, total);
    }

    private static Qty addQty(Qty a, Qty b) {
        return new Qty(a.systemQty().add(b.systemQty()), a.a4Qty().add(b.a4Qty()), a.ticketQty().add(b.ticketQty()));
    }

    static String formatPeriodLabel(String bizDate, String periodCode) {
        String day = bizDate == null ? "" : bizDate.trim();
        if (day.matches("\\d{4}-\\d{2}-\\d{2}")) {
            day = day.replace('-', '.');
        }
        String p = periodCode == null ? "" : periodCode.trim().toUpperCase();
        if ("DAY".equals(p) || "全日".equals(p) || "全天".equals(p)) {
            return day;
        }
        return day + p;
    }

    static String periodSubLabel(String periodCode) {
        String p = periodCode == null ? "" : periodCode.trim().toUpperCase();
        if ("B".equals(p)) {
            return "下午";
        }
        if ("A".equals(p)) {
            return "上午";
        }
        if ("DAY".equals(p) || "全日".equals(p) || "全天".equals(p) || p.isEmpty()) {
            return "全天";
        }
        return p;
    }

    public static boolean isDaily(String periodCode) {
        String p = periodCode == null ? "" : periodCode.trim().toUpperCase();
        return "DAY".equals(p) || "全日".equals(p) || "全天".equals(p);
    }

    public static String formatQty(BigDecimal q) {
        if (q == null || q.compareTo(BigDecimal.ZERO) == 0) {
            return "";
        }
        BigDecimal stripped = q.stripTrailingZeros();
        if (stripped.scale() < 0) {
            stripped = stripped.setScale(0, RoundingMode.UNNECESSARY);
        }
        return stripped.toPlainString();
    }
}
