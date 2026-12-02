package com.base.admin.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hslf.usermodel.HSLFShape;
import org.apache.poi.hslf.usermodel.HSLFSlide;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hslf.usermodel.HSLFTextShape;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 乐享解析接口没有正文时，从原文件字节抽出文字。图片和音视频不在这里处理。
 */
final class LexiangFileText {

    private static final int LIMIT = 30000;

    private LexiangFileText() {
    }

    static boolean isImage(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            return false;
        }
        return (bytes[0] == (byte) 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47)
                || (bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xD8)
                || (bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F')
                || (bytes[0] == 'B' && bytes[1] == 'M')
                || (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[8] == 'W' && bytes[9] == 'E');
    }

    static String extract(String name, byte[] bytes) {
        if (bytes == null || bytes.length == 0 || isImage(bytes)) {
            return "";
        }
        String byName = tryExtract(extension(name), bytes);
        if (StringUtils.hasText(byName)) {
            return cap(byName);
        }
        return cap(byMagic(bytes));
    }

    private static String tryExtract(String ext, byte[] bytes) {
        try {
            return switch (ext) {
                case "xlsx", "xlsm", "et" -> excel(bytes, true);
                case "xls" -> excel(bytes, false);
                case "docx" -> docx(bytes);
                case "doc", "wps" -> doc(bytes);
                case "pptx", "pptm" -> pptx(bytes);
                case "ppt" -> ppt(bytes);
                case "pdf" -> pdf(bytes);
                case "txt", "md", "csv", "json", "html", "htm" -> decodeText(bytes);
                default -> "";
            };
        } catch (Exception ex) {
            return "";
        }
    }

    private static String byMagic(byte[] bytes) {
        if (bytes.length >= 4 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F') {
            return quietly(() -> pdf(bytes));
        }
        if (bytes.length >= 2 && bytes[0] == 'P' && bytes[1] == 'K') {
            String excel = quietly(() -> excel(bytes, true));
            String word = quietly(() -> docx(bytes));
            String slide = quietly(() -> pptx(bytes));
            return longest(excel, word, slide);
        }
        if (bytes.length >= 4 && (bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF) {
            String excel = quietly(() -> excel(bytes, false));
            String word = quietly(() -> doc(bytes));
            String slide = quietly(() -> ppt(bytes));
            return longest(excel, word, slide);
        }
        String text = decodeText(bytes);
        return looksBinary(text) ? "" : text;
    }

    private static String excel(byte[] bytes, boolean xssf) throws Exception {
        DataFormatter formatter = new DataFormatter();
        StringBuilder sb = new StringBuilder();
        try (Workbook wb = xssf ? new XSSFWorkbook(new ByteArrayInputStream(bytes)) : new HSSFWorkbook(new ByteArrayInputStream(bytes))) {
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                Sheet sheet = wb.getSheetAt(s);
                if (sheet == null) {
                    continue;
                }
                if (StringUtils.hasText(sheet.getSheetName())) {
                    sb.append('【').append(sheet.getSheetName().trim()).append("】\n");
                }
                for (Row row : sheet) {
                    if (row == null) {
                        continue;
                    }
                    List<String> cells = new ArrayList<>();
                    for (Cell cell : row) {
                        String value = formatter.formatCellValue(cell).trim();
                        if (!value.isEmpty()) {
                            cells.add(value);
                        }
                    }
                    if (!cells.isEmpty()) {
                        sb.append(String.join("\t", cells)).append('\n');
                    }
                    if (sb.length() > LIMIT) {
                        return sb.toString();
                    }
                }
            }
        }
        return sb.toString();
    }

    private static String docx(byte[] bytes) throws Exception {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes));
             XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
            return extractor.getText();
        }
    }

    private static String doc(byte[] bytes) throws Exception {
        if (bytes.length >= 2 && bytes[0] == 'P' && bytes[1] == 'K') {
            return docx(bytes);
        }
        try (HWPFDocument doc = new HWPFDocument(new ByteArrayInputStream(bytes));
             WordExtractor extractor = new WordExtractor(doc)) {
            return extractor.getText();
        }
    }

    private static String pptx(byte[] bytes) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (XMLSlideShow ppt = new XMLSlideShow(new ByteArrayInputStream(bytes))) {
            int index = 1;
            for (XSLFSlide slide : ppt.getSlides()) {
                sb.append("【第").append(index++).append("页】\n");
                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTextShape text && StringUtils.hasText(text.getText())) {
                        sb.append(text.getText().trim()).append('\n');
                    }
                }
            }
        }
        return sb.toString();
    }

    private static String ppt(byte[] bytes) throws Exception {
        if (bytes.length >= 2 && bytes[0] == 'P' && bytes[1] == 'K') {
            return pptx(bytes);
        }
        StringBuilder sb = new StringBuilder();
        try (HSLFSlideShow ppt = new HSLFSlideShow(new ByteArrayInputStream(bytes))) {
            int index = 1;
            for (HSLFSlide slide : ppt.getSlides()) {
                sb.append("【第").append(index++).append("页】\n");
                for (HSLFShape shape : slide.getShapes()) {
                    if (shape instanceof HSLFTextShape text && StringUtils.hasText(text.getText())) {
                        sb.append(text.getText().trim()).append('\n');
                    }
                }
            }
        }
        return sb.toString();
    }

    private static String pdf(byte[] bytes) throws Exception {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(doc);
        }
    }

    private static String decodeText(byte[] bytes) {
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        if (!looksGarbled(utf8)) {
            return utf8;
        }
        String gbk = new String(bytes, Charset.forName("GBK"));
        return looksGarbled(gbk) ? utf8 : gbk;
    }

    private static boolean looksGarbled(String text) {
        if (!StringUtils.hasText(text)) {
            return true;
        }
        int bad = 0;
        int sample = Math.min(text.length(), 400);
        for (int i = 0; i < sample; i++) {
            if (text.charAt(i) == '\uFFFD') {
                bad++;
            }
        }
        return bad > 3;
    }

    private static boolean looksBinary(String text) {
        if (!StringUtils.hasText(text)) {
            return true;
        }
        int sample = Math.min(text.length(), 200);
        int controls = 0;
        for (int i = 0; i < sample; i++) {
            char c = text.charAt(i);
            if (c < 0x09 || (c > 0x0D && c < 0x20)) {
                controls++;
            }
        }
        return controls > sample / 10;
    }

    private static String extension(String name) {
        if (!StringUtils.hasText(name)) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase();
    }

    private static String longest(String... values) {
        String best = "";
        for (String value : values) {
            if (value != null && value.trim().length() > best.trim().length()) {
                best = value;
            }
        }
        return best;
    }

    private static String cap(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() > LIMIT ? trimmed.substring(0, LIMIT) : trimmed;
    }

    private static String quietly(TextCall call) {
        try {
            return call.read();
        } catch (Exception ex) {
            return "";
        }
    }

    @FunctionalInterface
    private interface TextCall {
        String read() throws Exception;
    }
}
