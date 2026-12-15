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
import java.util.ArrayList;
import java.util.List;
/**
 * 订单快照竖屏 PNG。
 */
@Component
public class OrderSnapshotImageRenderer {

    private static final int WIDTH = 900;
    private static final int[] COL_W = {70, 130, 170, 300, 230};
    private static final int TITLE_H = 48;
    private static final int HEADER_H = 56;
    private static final int ROW_H = 44;
    private static final int PAD_ROWS = 3;
    private static final Color BORDER = new Color(0x33, 0x33, 0x33);
    private static final Color TITLE_BG = new Color(0x5B, 0x9B, 0xD5);
    private static final Color HEADER_BG = new Color(0xD9, 0xE2, 0xF3);
    private static final Color TOTAL_BG = new Color(0xF8, 0xCB, 0xAD);
    private static final Color WHITE = Color.WHITE;

    public byte[] renderPng(OrderSnapshotSheet sheet) throws Exception {
        Font cellFont = OrderPortraitFonts.chinese(Font.PLAIN, 14);
        Font boldFont = OrderPortraitFonts.chinese(Font.BOLD, 14);
        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        Graphics2D probeG = probe.createGraphics();
        int[] rowHeights;
        int bodyHeight;
        try {
            probeG.setFont(cellFont);
            rowHeights = new int[sheet.rows().size()];
            bodyHeight = 0;
            for (int i = 0; i < sheet.rows().size(); i++) {
                rowHeights[i] = addressRowHeight(probeG, sheet.rows().get(i).briefAddress());
                bodyHeight += rowHeights[i];
            }
        } finally {
            probeG.dispose();
        }
        int height = TITLE_H + HEADER_H + bodyHeight + ROW_H * (PAD_ROWS + 1) + 4;
        BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(WHITE);
            g.fillRect(0, 0, WIDTH, height);

            Font titleFont = OrderPortraitFonts.chinese(Font.BOLD, 20);
            Font headerFont = OrderPortraitFonts.chinese(Font.BOLD, 13);

            int y = 0;
            g.setColor(TITLE_BG);
            g.fillRect(0, y, WIDTH, TITLE_H);
            g.setColor(WHITE);
            g.setFont(titleFont);
            String title = sheet.title() + (sheet.periodLabel().isEmpty() ? "" : " " + sheet.periodLabel());
            drawCentered(g, title, 0, y, WIDTH, TITLE_H);
            strokeOuter(g, y, TITLE_H);
            y += TITLE_H;

            String[] headers = {"序号", "收货人姓名\n（要全名）", "收货手机号\n前三位+后四位",
                    "收货地址\n省市区**单元门号", "货品*数量"};
            g.setColor(HEADER_BG);
            g.fillRect(0, y, WIDTH, HEADER_H);
            g.setColor(Color.BLACK);
            g.setFont(headerFont);
            drawHeaderRow(g, headers, y, HEADER_H);
            strokeGrid(g, y, HEADER_H);
            y += HEADER_H;

            g.setFont(cellFont);
            for (int i = 0; i < sheet.rows().size(); i++) {
                OrderSnapshotSheet.Row row = sheet.rows().get(i);
                int rowH = rowHeights[i];
                g.setColor(WHITE);
                g.fillRect(0, y, WIDTH, rowH);
                g.setColor(Color.BLACK);
                String[] cells = {
                        String.valueOf(row.seq()),
                        row.receiverName(),
                        row.maskedMobile(),
                        row.briefAddress(),
                        row.goodsText()
                };
                drawDataRow(g, cells, y, rowH, false);
                strokeGrid(g, y, rowH);
                y += rowH;
            }

            for (int i = 0; i < PAD_ROWS; i++) {
                g.setColor(WHITE);
                g.fillRect(0, y, WIDTH, ROW_H);
                strokeGrid(g, y, ROW_H);
                y += ROW_H;
            }

            g.setColor(TOTAL_BG);
            g.fillRect(0, y, WIDTH, ROW_H);
            g.setColor(Color.BLACK);
            g.setFont(boldFont);
            String[] total = {
                    "合计",
                    "一共" + sheet.totalOrders() + "订单",
                    "",
                    "",
                    "一共" + OrderSnapshotSheet.formatQty(sheet.totalPieces()) + "件货品"
            };
            drawDataRow(g, total, y, ROW_H, true);
            strokeGrid(g, y, ROW_H);
        } finally {
            g.dispose();
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        }
    }

    private void drawHeaderRow(Graphics2D g, String[] cells, int y, int h) {
        int x = 0;
        for (int i = 0; i < cells.length; i++) {
            drawWrappedCentered(g, cells[i], x, y, COL_W[i], h);
            x += COL_W[i];
        }
    }

    private void drawDataRow(Graphics2D g, String[] cells, int y, int h, boolean centerAll) {
        int x = 0;
        for (int i = 0; i < cells.length; i++) {
            String text = cells[i] == null ? "" : cells[i];
            if (i == 3 && !centerAll) {
                drawWrappedLeft(g, text, x, y, COL_W[i], h);
            } else {
                boolean center = centerAll || i == 0 || i == 2;
                if (center) {
                    drawCentered(g, text, x, y, COL_W[i], h);
                } else {
                    drawLeft(g, text, x, y, COL_W[i], h);
                }
            }
            x += COL_W[i];
        }
    }

    private void strokeGrid(Graphics2D g, int y, int h) {
        g.setColor(BORDER);
        g.setStroke(new BasicStroke(1.1f));
        g.drawRect(0, y, WIDTH - 1, h);
        int x = 0;
        for (int i = 0; i < COL_W.length - 1; i++) {
            x += COL_W[i];
            g.drawLine(x, y, x, y + h);
        }
    }

    private void strokeOuter(Graphics2D g, int y, int h) {
        g.setColor(BORDER);
        g.setStroke(new BasicStroke(1.1f));
        g.drawRect(0, y, WIDTH - 1, h);
    }

    private static void drawCentered(Graphics2D g, String text, int x, int y, int w, int h) {
        if (text == null || text.isEmpty()) {
            return;
        }
        FontMetrics fm = g.getFontMetrics();
        int tw = fm.stringWidth(text);
        int tx = x + Math.max(4, (w - tw) / 2);
        int ty = y + (h - fm.getHeight()) / 2 + fm.getAscent();
        g.drawString(clip(g, text, w - 8), tx, ty);
    }

    private static void drawLeft(Graphics2D g, String text, int x, int y, int w, int h) {
        if (text == null || text.isEmpty()) {
            return;
        }
        FontMetrics fm = g.getFontMetrics();
        int ty = y + (h - fm.getHeight()) / 2 + fm.getAscent();
        g.drawString(clip(g, text, w - 12), x + 6, ty);
    }

    private static void drawWrappedCentered(Graphics2D g, String text, int x, int y, int w, int h) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String[] lines = text.split("\n");
        FontMetrics fm = g.getFontMetrics();
        int totalH = fm.getHeight() * lines.length;
        int ty = y + (h - totalH) / 2 + fm.getAscent();
        for (String line : lines) {
            int tw = fm.stringWidth(line);
            int tx = x + Math.max(2, (w - tw) / 2);
            g.drawString(clip(g, line, w - 6), tx, ty);
            ty += fm.getHeight();
        }
    }

    private static int addressRowHeight(Graphics2D g, String address) {
        FontMetrics fm = g.getFontMetrics();
        int lines = wrap(fm, address == null ? "" : address, COL_W[3] - 12).size();
        return Math.max(ROW_H, lines * fm.getHeight() + 12);
    }

    private static void drawWrappedLeft(Graphics2D g, String text, int x, int y, int w, int h) {
        FontMetrics fm = g.getFontMetrics();
        List<String> lines = wrap(fm, text, w - 12);
        int block = fm.getHeight() * lines.size();
        int ty = y + Math.max(4, (h - block) / 2) + fm.getAscent();
        for (String line : lines) {
            g.drawString(line, x + 6, ty);
            ty += fm.getHeight();
        }
    }

    /** 地址按列宽换行，不截成省略号，末尾门牌会完整画出来。 */
    static List<String> wrap(FontMetrics fm, String text, int maxW) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            lines.add("");
            return lines;
        }
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                lines.add(current.toString());
                current.setLength(0);
                continue;
            }
            String next = current.toString() + c;
            if (current.length() > 0 && fm.stringWidth(next) > maxW) {
                lines.add(current.toString());
                current.setLength(0);
                current.append(c);
            } else {
                current.append(c);
            }
        }
        lines.add(current.toString());
        return lines;
    }

    private static String clip(Graphics2D g, String text, int maxW) {
        FontMetrics fm = g.getFontMetrics();
        if (fm.stringWidth(text) <= maxW) {
            return text;
        }
        String ellipsis = "…";
        int n = text.length();
        while (n > 0 && fm.stringWidth(text.substring(0, n) + ellipsis) > maxW) {
            n--;
        }
        return text.substring(0, Math.max(0, n)) + ellipsis;
    }

}
