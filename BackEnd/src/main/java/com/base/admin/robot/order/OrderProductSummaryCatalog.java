package com.base.admin.robot.order;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 产品维时段汇总固定行（对齐客服部竖表样式）。
 */
public final class OrderProductSummaryCatalog {

    public enum Band {
        BLUE(new Color(0xB8, 0xD4, 0xE8), new Color(0x9B, 0xC2, 0xE6)),
        ORANGE(new Color(0xF8, 0xC9, 0xA0), new Color(0xF4, 0xB1, 0x83)),
        GREEN(new Color(0xC5, 0xE0, 0xB3), new Color(0xA8, 0xD0, 0x8D)),
        RED(new Color(0xF4, 0xB1, 0xB1), new Color(0xEE, 0x8F, 0x8F)),
        WHITE(Color.WHITE, Color.WHITE),
        TOTAL(new Color(0xF8, 0xCB, 0xAD), new Color(0xF4, 0xB1, 0x83)),
        OTHER(new Color(0xF2, 0xF2, 0xF2), new Color(0xE0, 0xE0, 0xE0));

        public final Color fill;
        public final Color altFill;

        Band(Color fill, Color altFill) {
            this.fill = fill;
            this.altFill = altFill;
        }
    }

    public enum Channel {
        SYSTEM("系统单"),
        A4("A4"),
        TICKET("小票");

        public final String label;

        Channel(String label) {
            this.label = label;
        }
    }

    public record ProductDef(String displayName, Band band, boolean nanjiangHighlight, String... aliases) {
    }

    /** 报单固定关注的商品，顺序和底色跟客服部样表一致。时段里多出来的品名追加在表尾。 */
    private static final List<ProductDef> ROWS = List.of(
            def("金羯羊全羊", Band.BLUE, "金羯羊·全羊"),
            def("金羯羊精选", Band.BLUE, "金羯羊·精选"),
            def("追风驹俐全羊", Band.BLUE, "追风驹俐·全羊", "追风全羊"),
            def("冰碴驹俐全羊", Band.BLUE, "冰碴驹俐·全羊", "冰碴全羊"),
            def("冰碴驹俐精选", Band.BLUE, "冰碴驹俐·精选"),
            def("冰碴驹俐精品", Band.BLUE, "冰碴驹俐·精品"),
            def("小羯羊全羊", Band.BLUE, "小羯羊·全羊"),
            def("小羯羊精选", Band.BLUE, "小羯羊·精选"),
            def("小羯羊精品羊腿", Band.BLUE, "小羯羊·精品羊腿"),
            def("小羯羊精选羊排", Band.BLUE, "小羯羊·精选羊排"),
            def("小羯羊精品羊腿肉", Band.BLUE, "小羯羊·精品羊腿肉", "小羯羊羊腿纯肉", "小羯羊·羊腿纯肉", "羊腿纯肉"),
            def("乳羔羊全羊", Band.BLUE, "乳羔羊·全羊"),
            def("乳羔羊精品", Band.BLUE, "乳羔羊·精品"),
            def("乳羔羊精品羊排", Band.BLUE, "乳羔羊·精品羊排"),
            def("乳羔羊精品法式羊腱", Band.BLUE, "乳羔羊·精品法式羊腱", "法式羊腱"),
            nanjiang("乳羔羊全羊（南疆）", "乳羔羊全羊 (南疆)", "乳羔羊全羊(南疆)", "乳羔羊南疆", "南疆乳羔羊", "乳羔羊·南疆羊", "南疆羊"),
            def("乳羔羊精品羊蝎子", Band.BLUE, "乳羔羊精品羊蝎", "乳羔羊·精品羊蝎子", "乳羔羊·精品羊蝎"),
            def("草膘牛精品", Band.ORANGE, "草膘牛·精品"),
            def("草膘牛精选", Band.ORANGE, "草膘牛·精选"),
            def("草膘牛原切牛腩", Band.ORANGE, "草膘牛·原切牛腩", "原切牛腩"),
            def("草膘牛精品牛肋排", Band.ORANGE, "草膘牛·精品牛肋排"),
            def("哪哒尔精品生马肠", Band.WHITE, "马肠", "生马肠", "哪哒尔"),
            def("新疆胡杨鸽", Band.WHITE, "胡杨鸽"),
            def("羊小鲜A款", Band.WHITE, "羊小鲜"),
            def("小巴依羊鲜鲜", Band.WHITE),
            def("冰碴驹俐尝鲜装", Band.RED, "冰碴尝鲜装", "尝鲜装"),
            def("玛园窑熏羊肉", Band.RED, "玛园窑", "熏羊肉")
    );

    private OrderProductSummaryCatalog() {
    }

    public static List<ProductDef> rows() {
        return ROWS;
    }

    public static ProductDef match(String productName) {
        String needle = normalize(productName);
        if (needle.isEmpty()) {
            return null;
        }
        ProductDef best = null;
        int bestScore = 0;
        for (ProductDef def : ROWS) {
            for (String alias : def.aliases()) {
                String a = normalize(alias);
                if (a.isEmpty()) {
                    continue;
                }
                if (needle.equals(a)) {
                    return def;
                }
                if (needle.contains(a) || a.contains(needle)) {
                    int score = Math.min(needle.length(), a.length());
                    if (score > bestScore) {
                        bestScore = score;
                        best = def;
                    }
                }
            }
        }
        return best;
    }

    /** 小羯羊羊腿纯肉、小羯羊精品羊腿肉都收成小羯羊精品羊腿肉。不是这两种写法时返回 null。 */
    public static String collectedName(String productName) {
        String needle = normalize(productName);
        if (needle.equals(normalize("小羯羊羊腿纯肉")) || needle.equals(normalize("小羯羊精品羊腿肉"))) {
            return "小羯羊精品羊腿肉";
        }
        return null;
    }

    /** 按原文品名或已写入的品名，把上述两种写法收成同一个品名。 */
    public static void applyCollectedName(OrderBatch batch) {
        if (batch == null || batch.getLines() == null) {
            return;
        }
        for (OrderLine line : batch.getLines()) {
            applyCollectedName(line);
        }
    }

    public static void applyCollectedName(OrderLine line) {
        if (line == null) {
            return;
        }
        String canon = collectedName(line.getOriginalProductName());
        if (canon == null && !hasText(line.getOriginalProductName())) {
            canon = collectedName(line.getProductName());
        }
        if (canon == null || canon.equals(line.getProductName())) {
            return;
        }
        if (!hasText(line.getOriginalProductName())) {
            line.setOriginalProductName(line.getProductName());
        }
        line.setProductName(canon);
    }

    public static Channel detectChannel(OrderLine line) {
        String bag = (safe(line.getRemark()) + " "
                + safe(line.getSystemRemark()) + " "
                + safe(line.getSalesperson()) + " "
                + safe(line.getInvoiceType()) + " "
                + safe(line.getInvoiceKind())).toLowerCase(Locale.ROOT);
        if (bag.contains("小票") || bag.contains("收据")) {
            return Channel.TICKET;
        }
        if (bag.contains("系统单") || bag.contains("系统") || bag.contains("erp") || bag.contains("企得宝")) {
            return Channel.SYSTEM;
        }
        if (bag.contains("a4")) {
            return Channel.A4;
        }
        // 下单群客服整理单默认计入 A4（与样表一致）
        return Channel.A4;
    }

    public static String normalize(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("·", "")
                .replace("・", "")
                .replace(" ", "")
                .replace("　", "")
                .replace("（", "(")
                .replace("）", ")")
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    private static ProductDef def(String display, Band band, String... aliases) {
        List<String> all = new ArrayList<>();
        all.add(display);
        if (aliases != null) {
            for (String a : aliases) {
                if (a != null && !a.isBlank()) {
                    all.add(a.trim());
                }
            }
        }
        return new ProductDef(display, band, false, all.toArray(String[]::new));
    }

    private static ProductDef nanjiang(String display, String... aliases) {
        List<String> all = new ArrayList<>();
        all.add(display);
        if (aliases != null) {
            for (String a : aliases) {
                if (a != null && !a.isBlank()) {
                    all.add(a.trim());
                }
            }
        }
        return new ProductDef(display, Band.BLUE, true, all.toArray(String[]::new));
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
