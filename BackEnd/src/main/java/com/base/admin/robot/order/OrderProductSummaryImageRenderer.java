package com.base.admin.robot.order;

import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.List;

/**
 * 产品维时段汇总竖屏 PNG（手机钉钉预览友好）。
 */
@Component
public class OrderProductSummaryImageRenderer {

    private static final int WIDTH = 750;
    private static final int COL_PRODUCT = 300;
    private static final int COL_QTY = (WIDTH - COL_PRODUCT) / 3;
    private static final int ROW_H = 40;
    private static final int TITLE_H = 48;
    private static final int PERIOD_H = 36;
    private static final int HEADER_H = 36;
    private static final int SUB_H = 30;
    private static final Color BORDER = new Color(0x33, 0x33, 0x33);
    private static final Color TITLE_BG = new Color(0x5B, 0x9B, 0xD5);
    private static final Color WHITE = Color.WHITE;
    private static final Color NANJIANG = new Color(0xC0, 0x00, 0x00);

    public byte[] renderPng(OrderProductSummarySheet sheet) throws Exception {
        List<OrderProductSummarySheet.Row> rows = sheet.rows();
        int height = TITLE_H + PERIOD_H + HEADER_H + SUB_H + ROW_H * (rows.size() + 1) + 8;
        BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(WHITE);
            g.fillRect(0, 0, WIDTH, height);

            Font titleFont = chineseFont(Font.BOLD, 22);
            Font headerFont = chineseFont(Font.BOLD, 16);
            Font cellFont = chineseFont(Font.PLAIN, 15);
            Font boldFont = chineseFont(Font.BOLD, 15);

            int y = 0;
            // title: left blank product area + blue banner
            g.setColor(WHITE);
            g.fillRect(0, y, COL_PRODUCT, TITLE_H);
            g.setColor(TITLE_BG);
            g.fillRect(COL_PRODUCT, y, WIDTH - COL_PRODUCT, TITLE_H);
            g.setColor(WHITE);
            g.setFont(titleFont);
            drawCentered(g, sheet.title(), COL_PRODUCT, y, WIDTH - COL_PRODUCT, TITLE_H);
            strokeGrid(g, y, TITLE_H);
            y += TITLE_H;

            // period
            g.setColor(WHITE);
            g.fillRect(0, y, WIDTH, PERIOD_H);
            g.setColor(Color.BLACK);
            g.setFont(headerFont);
            drawCentered(g, sheet.periodLabel(), COL_PRODUCT, y, WIDTH - COL_PRODUCT, PERIOD_H);
            strokeGrid(g, y, PERIOD_H);
            y += PERIOD_H;

            // headers
            String[] headers = {"产品", "系统单", "A4", "小票"};
            g.setFont(headerFont);
            g.setColor(WHITE);
            g.fillRect(0, y, WIDTH, HEADER_H);
            g.setColor(Color.BLACK);
            drawCellText(g, headers[0], 0, y, COL_PRODUCT, HEADER_H, true);
            drawCellText(g, headers[1], COL_PRODUCT, y, COL_QTY, HEADER_H, true);
            drawCellText(g, headers[2], COL_PRODUCT + COL_QTY, y, COL_QTY, HEADER_H, true);
            drawCellText(g, headers[3], COL_PRODUCT + COL_QTY * 2, y, COL_QTY, HEADER_H, true);
            strokeGrid(g, y, HEADER_H);
            y += HEADER_H;

            // sub header under A4
            g.setColor(WHITE);
            g.fillRect(0, y, WIDTH, SUB_H);
            g.setColor(Color.DARK_GRAY);
            g.setFont(cellFont);
            drawCellText(g, sheet.periodSubLabel() == null ? "" : sheet.periodSubLabel(),
                    COL_PRODUCT + COL_QTY, y, COL_QTY, SUB_H, true);
            strokeGrid(g, y, SUB_H);
            y += SUB_H;

            for (OrderProductSummarySheet.Row row : rows) {
                paintRow(g, y, row.band().fill, row.displayName(), row.qty(),
                        row.nanjiangHighlight() ? boldFont : cellFont,
                        row.nanjiangHighlight());
                y += ROW_H;
            }

            paintRow(g, y, OrderProductSummaryCatalog.Band.TOTAL.fill, "总件数", sheet.grandTotal(), boldFont, false);
        } finally {
            g.dispose();
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        }
    }

    private void paintRow(Graphics2D g, int y, Color bg, String name, OrderProductSummarySheet.Qty qty,
                          Font font, boolean nanjiang) {
        g.setColor(bg);
        g.fillRect(0, y, WIDTH, ROW_H);
        g.setFont(font);
        if (nanjiang && name.contains("南疆")) {
            drawNanjiangName(g, name, 0, y, COL_PRODUCT, ROW_H);
        } else {
            g.setColor(Color.BLACK);
            drawCellText(g, name, 0, y, COL_PRODUCT, ROW_H, false);
        }
        g.setColor(Color.BLACK);
        drawCellText(g, OrderProductSummarySheet.formatQty(qty.systemQty()), COL_PRODUCT, y, COL_QTY, ROW_H, true);
        drawCellText(g, OrderProductSummarySheet.formatQty(qty.a4Qty()), COL_PRODUCT + COL_QTY, y, COL_QTY, ROW_H, true);
        drawCellText(g, OrderProductSummarySheet.formatQty(qty.ticketQty()), COL_PRODUCT + COL_QTY * 2, y, COL_QTY, ROW_H, true);
        strokeGrid(g, y, ROW_H);
    }

    private void drawNanjiangName(Graphics2D g, String name, int x, int y, int w, int h) {
        int idx = name.indexOf("南疆");
        FontMetrics fm = g.getFontMetrics();
        int textY = y + (h - fm.getHeight()) / 2 + fm.getAscent();
        int textX = x + 10;
        if (idx <= 0) {
            g.setColor(NANJIANG);
            g.drawString(name, textX, textY);
            return;
        }
        String left = name.substring(0, idx);
        String mid = "南疆";
        String right = name.substring(idx + mid.length());
        g.setColor(Color.BLACK);
        g.drawString(left, textX, textY);
        textX += fm.stringWidth(left);
        g.setColor(NANJIANG);
        g.drawString(mid, textX, textY);
        textX += fm.stringWidth(mid);
        g.setColor(Color.BLACK);
        g.drawString(right, textX, textY);
    }

    private void strokeGrid(Graphics2D g, int y, int h) {
        g.setColor(BORDER);
        g.setStroke(new BasicStroke(1.2f));
        g.drawRect(0, y, WIDTH - 1, h);
        g.drawLine(COL_PRODUCT, y, COL_PRODUCT, y + h);
        g.drawLine(COL_PRODUCT + COL_QTY, y, COL_PRODUCT + COL_QTY, y + h);
        g.drawLine(COL_PRODUCT + COL_QTY * 2, y, COL_PRODUCT + COL_QTY * 2, y + h);
    }

    private static void drawCentered(Graphics2D g, String text, int x, int y, int w, int h) {
        FontMetrics fm = g.getFontMetrics();
        int tx = x + (w - fm.stringWidth(text)) / 2;
        int ty = y + (h - fm.getHeight()) / 2 + fm.getAscent();
        g.drawString(text, Math.max(x + 4, tx), ty);
    }

    private static void drawCellText(Graphics2D g, String text, int x, int y, int w, int h, boolean center) {
        if (text == null || text.isEmpty()) {
            return;
        }
        FontMetrics fm = g.getFontMetrics();
        int tx = center ? x + (w - fm.stringWidth(text)) / 2 : x + 10;
        int ty = y + (h - fm.getHeight()) / 2 + fm.getAscent();
        g.drawString(text, Math.max(x + 4, tx), ty);
    }

    private static Font chineseFont(int style, int size) {
        String[] candidates = {
                "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "微软雅黑",
                "Noto Sans CJK SC", "WenQuanYi Micro Hei", "STHeiti", "SimHei"
        };
        for (String name : candidates) {
            Font font = new Font(name, style, size);
            String family = font.getFamily();
            if (family != null && !family.equalsIgnoreCase("Dialog") && !family.equalsIgnoreCase("SansSerif")) {
                return font;
            }
            if (family != null && family.equalsIgnoreCase(name)) {
                return font;
            }
        }
        return new Font(Font.SANS_SERIF, style, size);
    }

    /** 测试辅助：空数量不画数字。 */
    static boolean isBlankQty(BigDecimal q) {
        return q == null || q.compareTo(BigDecimal.ZERO) == 0;
    }
}
