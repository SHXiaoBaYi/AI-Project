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
 * 补全后的发货单竖屏图，钉钉里可直接点开查看。
 */
@Component
public class OrderShipCompletedImageRenderer {

    private static final int WIDTH = 750;
    private static final int[] COL_W = {140, 230, 150, 230};
    private static final int TITLE_H = 48;
    private static final int META_H = 58;
    private static final int HEADER_H = 40;
    private static final int LINE_H = 22;
    private static final int MAX_ROWS = 40;
    private static final Color BORDER = new Color(0x33, 0x33, 0x33);
    private static final Color TITLE_BG = new Color(0x5B, 0x9B, 0xD5);
    private static final Color HEADER_BG = new Color(0xD9, 0xE2, 0xF3);
    private static final Color FILLED_BG = new Color(0xFF, 0xF2, 0xCC);
    private static final Color BLOCK_BG = new Color(0xFC, 0xE4, 0xD6);
    private static final Color WHITE = Color.WHITE;

    public byte[] render(OrderBatch batch) throws Exception {
        List<OrderLine> lines = batch == null || batch.getLines() == null ? List.of() : batch.getLines();
        int shown = Math.min(lines.size(), MAX_ROWS);
        Font cellFont = OrderPortraitFonts.chinese(Font.PLAIN, 14);
        Font headerFont = OrderPortraitFonts.chinese(Font.BOLD, 15);
        Font titleFont = OrderPortraitFonts.chinese(Font.BOLD, 20);
        int[] rowHeights = new int[shown];
        int body = 0;
        String collected = collectedOf(batch);
        int collectedH = 0;
        BufferedImage measure = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        Graphics2D mg = measure.createGraphics();
        try {
            mg.setFont(cellFont);
            if (!collected.isEmpty()) {
                int linesN = Math.max(1, wrap(mg, collected.replace("\n", "　"), WIDTH - 24).size());
                collectedH = linesN * LINE_H + 16;
            }
            for (int i = 0; i < shown; i++) {
                OrderLine line = lines.get(i);
                int linesN = Math.max(1, Math.max(
                        wrap(mg, receiver(line), COL_W[0] - 12).size(),
                        Math.max(wrap(mg, address(line), COL_W[1] - 12).size(),
                                Math.max(wrap(mg, product(line), COL_W[2] - 12).size(),
                                        wrap(mg, shownRemark(line), COL_W[3] - 12).size()))));
                rowHeights[i] = Math.max(44, linesN * LINE_H + 12);
                body += rowHeights[i];
            }
        } finally {
            mg.dispose();
        }
        int foot = lines.size() > shown ? 36 : 0;
        int height = collectedH + TITLE_H + META_H + HEADER_H + body + foot + 2;
        BufferedImage image = new BufferedImage(WIDTH, Math.max(height, TITLE_H + HEADER_H + 44), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(WHITE);
            g.fillRect(0, 0, WIDTH, image.getHeight());

            int y = 0;
            if (!collected.isEmpty()) {
                g.setFont(cellFont);
                List<String> collectedLines = wrap(g, collected.replace("\n", "　"), WIDTH - 24);
                collectedH = Math.max(collectedH, Math.max(1, collectedLines.size()) * LINE_H + 16);
                g.setColor(FILLED_BG);
                g.fillRect(0, y, WIDTH, collectedH);
                g.setColor(Color.BLACK);
                FontMetrics fm = g.getFontMetrics();
                int ty = y + 8 + fm.getAscent();
                for (String line : collectedLines) {
                    g.drawString(line, 12, ty);
                    ty += fm.getHeight();
                }
                stroke(g, y, collectedH);
                y += collectedH;
            }
            g.setColor(TITLE_BG);
            g.fillRect(0, y, WIDTH, TITLE_H);
            g.setColor(WHITE);
            g.setFont(titleFont);
            drawCentered(g, "发货单", 0, y, WIDTH, TITLE_H);
            stroke(g, y, TITLE_H);
            y += TITLE_H;

            g.setColor(new Color(0xF7, 0xF9, 0xFC));
            g.fillRect(0, y, WIDTH, META_H);
            g.setColor(Color.BLACK);
            g.setFont(cellFont);
            drawMeta(g, batch, y);
            stroke(g, y, META_H);
            y += META_H;

            g.setColor(HEADER_BG);
            g.fillRect(0, y, WIDTH, HEADER_H);
            g.setColor(Color.BLACK);
            g.setFont(headerFont);
            drawRow(g, new String[]{"收货人", "地址", "商品及数量", "信息备注"}, y, HEADER_H, true);
            stroke(g, y, HEADER_H);
            y += HEADER_H;

            g.setFont(cellFont);
            for (int i = 0; i < shown; i++) {
                OrderLine line = lines.get(i);
                String remark = shownRemark(line);
                boolean blocked = line.getAddressStatus() == OrderAddressStatus.BLOCK;
                g.setColor(!remark.isEmpty() ? (blocked ? BLOCK_BG : FILLED_BG) : WHITE);
                if (remark.isEmpty()) {
                    g.setColor(WHITE);
                }
                g.fillRect(0, y, WIDTH, rowHeights[i]);
                g.setColor(Color.BLACK);
                drawRow(g, new String[]{receiver(line), address(line), product(line), remark}, y, rowHeights[i], false);
                stroke(g, y, rowHeights[i]);
                y += rowHeights[i];
            }
            if (foot > 0) {
                g.setColor(WHITE);
                g.fillRect(0, y, WIDTH, foot);
                g.setColor(Color.BLACK);
                g.setFont(headerFont);
                drawCentered(g, "共 " + lines.size() + " 行，此处展示前 " + shown + " 行，完整内容见 Excel",
                        0, y, WIDTH, foot);
            }
        } finally {
            g.dispose();
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        }
    }

    private static String collectedOf(OrderBatch batch) {
        if (batch == null || batch.getDisplayCollected() == null) {
            return "";
        }
        return batch.getDisplayCollected().replace("手动收集", "").trim();
    }

    private static String shownRemark(OrderLine line) {
        String display = line.getDisplayInfoRemark();
        if (display != null && !display.isBlank()) {
            return display;
        }
        return OrderShipExcelReply.remarkOf(line);
    }

    private static void drawMeta(Graphics2D g, OrderBatch batch, int y) {
        OrderLine head = batch.getLines().isEmpty() ? new OrderLine() : batch.getLines().get(0);
        String sender = join(head.getSenderName(), head.getSenderMobile());
        String member = join(batch.getMemberName(), batch.getMemberMobile());
        FontMetrics fm = g.getFontMetrics();
        int base = y + 8 + fm.getAscent();
        g.drawString("发货人  " + sender, 12, base);
        g.drawString("会员（积分到）  " + member, 12, base + fm.getHeight() + 4);
    }

    private static String join(String a, String b) {
        String left = a == null ? "" : a.trim();
        String right = b == null ? "" : b.trim();
        String text = (left + " " + right).trim();
        return text.isEmpty() ? "—" : text;
    }

    private static String receiver(OrderLine line) {
        String name = line.getReceiverName() == null ? "" : line.getReceiverName();
        String mobile = line.getReceiverMobile() == null ? "" : line.getReceiverMobile();
        return (name + " " + mobile).trim();
    }

    private static String address(OrderLine line) {
        if (line.getFullAddress() != null && !line.getFullAddress().isBlank()) {
            return line.getFullAddress();
        }
        return line.getRawAddress() == null ? "" : line.getRawAddress();
    }

    private static String product(OrderLine line) {
        String name = line.getProductName() == null ? "" : line.getProductName().trim();
        String qty = line.getQuantity() == null ? "" : line.getQuantity().stripTrailingZeros().toPlainString();
        if (name.isEmpty()) {
            return "";
        }
        return qty.isEmpty() ? name : name + " " + qty + "件";
    }

    private void drawRow(Graphics2D g, String[] cells, int y, int h, boolean center) {
        int x = 0;
        for (int i = 0; i < cells.length; i++) {
            List<String> lines = wrap(g, cells[i] == null ? "" : cells[i], COL_W[i] - 12);
            FontMetrics fm = g.getFontMetrics();
            int total = fm.getHeight() * Math.max(1, lines.size());
            int ty = y + Math.max(4, (h - total) / 2) + fm.getAscent();
            for (String line : lines) {
                int tx = x + 6;
                if (center) {
                    int tw = fm.stringWidth(line);
                    tx = x + Math.max(4, (COL_W[i] - tw) / 2);
                }
                g.drawString(line, tx, ty);
                ty += fm.getHeight();
            }
            x += COL_W[i];
        }
    }

    private void stroke(Graphics2D g, int y, int h) {
        g.setColor(BORDER);
        g.setStroke(new BasicStroke(1f));
        g.drawRect(0, y, WIDTH - 1, h);
        int x = 0;
        for (int i = 0; i < COL_W.length - 1; i++) {
            x += COL_W[i];
            g.drawLine(x, y, x, y + h);
        }
    }

    private static void drawCentered(Graphics2D g, String text, int x, int y, int w, int h) {
        FontMetrics fm = g.getFontMetrics();
        int tw = fm.stringWidth(text);
        g.drawString(text, x + Math.max(4, (w - tw) / 2), y + (h - fm.getHeight()) / 2 + fm.getAscent());
    }

    private static List<String> wrap(Graphics2D g, String text, int maxW) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isBlank()) {
            lines.add("");
            return lines;
        }
        FontMetrics fm = g.getFontMetrics();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\n') {
                lines.add(cur.toString());
                cur.setLength(0);
                continue;
            }
            if (fm.stringWidth(cur.toString() + ch) > maxW && !cur.isEmpty()) {
                lines.add(cur.toString());
                cur.setLength(0);
            }
            cur.append(ch);
        }
        if (!cur.isEmpty()) {
            lines.add(cur.toString());
        }
        return lines;
    }
}
