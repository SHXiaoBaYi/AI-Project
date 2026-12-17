package com.base.admin.robot.order;

import org.springframework.util.StringUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 整张发货单一次识别时，标题和靠下的格子会被缩小，形近字容易看错。
 * 高图先裁标题，再按横条分段，客服姓名以标题条为准。
 */
public final class OrderSheetVision {

    static final int TALL = 1000;
    static final int BAND = 880;
    static final int OVERLAP = 160;

    private static final Pattern LABELED_SALES = Pattern.compile(
            "(?:营业员|销售员)\\s*[:：]\\s*([\\u4e00-\\u9fa5]{1,4})");
    private static final Pattern TITLE_SALES = Pattern.compile(
            "客服(?!部)\\s*[:：\\-]?\\s*([\\u4e00-\\u9fa5]{1,4})");
    private static final Pattern POINTS = Pattern.compile("积分到?\\s*[:：]?\\s*(\\d{4,})");
    private static final Pattern PHONE = Pattern.compile("(?:1\\d{10}|400\\d{7,8})");

    private OrderSheetVision() {
    }

    public record Piece(String role, byte[] png) {
    }

    /** 矮图原样整张。高图返回 HEADER 和若干 BODY。读图失败时退回原图。 */
    public static List<Piece> pieces(byte[] image) {
        BufferedImage src = read(image);
        if (src == null || src.getHeight() < TALL || src.getWidth() < 80) {
            return List.of(new Piece("FULL", image));
        }
        List<Piece> out = new ArrayList<>();
        int width = src.getWidth();
        int height = src.getHeight();
        int headerH = headerHeight(height);
        byte[] header = png(src.getSubimage(0, 0, width, headerH));
        if (header.length == 0) {
            return List.of(new Piece("FULL", image));
        }
        out.add(new Piece("HEADER", header));
        int y = Math.max(0, headerH - 40);
        while (y < height) {
            int sliceH = Math.min(BAND, height - y);
            if (sliceH < 80) {
                break;
            }
            byte[] body = png(src.getSubimage(0, y, width, sliceH));
            if (body.length > 0) {
                out.add(new Piece("BODY", body));
            }
            if (y + sliceH >= height) {
                break;
            }
            y += BAND - OVERLAP;
        }
        return out.size() >= 2 ? out : List.of(new Piece("FULL", image));
    }

    static int headerHeight(int height) {
        return Math.min(Math.max(280, height / 8), 480);
    }

    /**
     * 标题条里的客服姓名盖过正文里看错的姓名。数据行按电话去重，重叠的半行让给更完整的一行。
     */
    public static String merge(String headerText, List<String> bodies) {
        String name = salesName(headerText);
        String headerRow = headerRow(headerText);
        Map<String, String> rows = new LinkedHashMap<>();
        String points = pointsLine(headerText);
        if (bodies != null) {
            for (String body : bodies) {
                if (!StringUtils.hasText(body)) {
                    continue;
                }
                if (!StringUtils.hasText(name)) {
                    name = salesName(body);
                }
                if (!StringUtils.hasText(headerRow)) {
                    headerRow = headerRow(body);
                }
                if (!StringUtils.hasText(points)) {
                    points = pointsLine(body);
                }
                for (String raw : body.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
                    String line = raw == null ? "" : raw.trim();
                    if (!StringUtils.hasText(line) || isHeaderLine(line) || isMetaLine(line)) {
                        continue;
                    }
                    String key = rowKey(line);
                    String prev = rows.get(key);
                    if (prev == null || line.length() > prev.length()) {
                        rows.put(key, line);
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(name)) {
            sb.append("营业员：").append(name).append('\n');
        }
        if (StringUtils.hasText(headerRow)) {
            sb.append(headerRow).append('\n');
        }
        for (String line : rows.values()) {
            sb.append(line).append('\n');
        }
        if (StringUtils.hasText(points)) {
            sb.append(points).append('\n');
        }
        return sb.toString().trim();
    }

    static String salesName(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        Matcher labeled = LABELED_SALES.matcher(text);
        if (labeled.find()) {
            return labeled.group(1).trim();
        }
        Matcher title = TITLE_SALES.matcher(text);
        if (title.find()) {
            return title.group(1).trim();
        }
        return "";
    }

    private static String headerRow(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        for (String raw : text.replace("\r\n", "\n").split("\n")) {
            String line = raw.trim();
            if (isHeaderLine(line)) {
                return line;
            }
        }
        return "";
    }

    private static boolean isHeaderLine(String line) {
        String compact = line.replace(" ", "").replace("\t", "");
        boolean party = compact.contains("收件人") || compact.contains("收货人");
        return party && compact.contains("地址") && (compact.contains("产品") || compact.contains("品名") || compact.contains("商品"));
    }

    private static boolean isMetaLine(String line) {
        return line.startsWith("营业员") || line.startsWith("销售") || line.contains("共计")
                || line.contains("应付") || line.contains("合计") || line.contains("积分");
    }

    private static String pointsLine(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        Matcher matcher = POINTS.matcher(text);
        if (!matcher.find()) {
            return "";
        }
        return "积分到：" + matcher.group(1);
    }

    private static String rowKey(String line) {
        String compact = line.replace(" ", "").replace("\t", "");
        Matcher matcher = PHONE.matcher(compact);
        String first = matcher.find() ? matcher.group() : "";
        String second = matcher.find() ? matcher.group() : "";
        if (!StringUtils.hasText(first)) {
            return compact;
        }
        return first + "|" + second + "|" + tailToken(compact, second.isEmpty() ? first : second);
    }

    private static String tailToken(String compact, String phone) {
        int at = compact.lastIndexOf(phone);
        String tail = at < 0 ? compact : compact.substring(at + phone.length());
        String[] parts = tail.split("\\d+(?:\\.\\d+)?");
        String token = "";
        for (String part : parts) {
            String cleaned = part.replaceAll("[^\\u4e00-\\u9fa5A-Za-z]", "");
            if (cleaned.length() >= 2) {
                token = cleaned;
            }
        }
        return token;
    }

    private static BufferedImage read(byte[] image) {
        if (image == null || image.length < 32) {
            return null;
        }
        try {
            return ImageIO.read(new ByteArrayInputStream(image));
        } catch (Exception ex) {
            return null;
        }
    }

    private static byte[] png(BufferedImage image) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "png", out)) {
                return new byte[0];
            }
            return out.toByteArray();
        } catch (Exception ex) {
            return new byte[0];
        }
    }
}
