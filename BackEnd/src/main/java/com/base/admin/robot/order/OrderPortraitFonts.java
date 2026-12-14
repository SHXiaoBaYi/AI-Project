package com.base.admin.robot.order;

import lombok.extern.slf4j.Slf4j;

import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 竖屏快照中文字体：优先 classpath / 常见系统字体，并确认能画出「中」。
 */
@Slf4j
public final class OrderPortraitFonts {

    private static volatile Font base;

    private OrderPortraitFonts() {
    }

    public static Font chinese(int style, int size) {
        Font loaded = loadBase();
        if (loaded != null) {
            return loaded.deriveFont(style, (float) size);
        }
        return new Font(Font.SANS_SERIF, style, size);
    }

    public static boolean canDrawChinese() {
        Font font = chinese(Font.PLAIN, 16);
        return font.canDisplay('中') && font.canDisplay('单');
    }

    private static Font loadBase() {
        Font cached = base;
        if (cached != null) {
            return cached;
        }
        synchronized (OrderPortraitFonts.class) {
            if (base != null) {
                return base;
            }
            Font fromFile = fromFiles();
            if (fromFile != null && fromFile.canDisplay('中')) {
                base = fromFile;
                return base;
            }
            Font fromFamily = fromInstalledFamilies();
            if (fromFamily != null && fromFamily.canDisplay('中')) {
                base = fromFamily;
                return base;
            }
            log.warn("未找到可显示中文的字体，竖屏快照可能是方框");
            return null;
        }
    }

    private static Font fromFiles() {
        List<String> paths = new ArrayList<>();
        paths.add("fonts/NotoSansSC-Regular.otf");
        for (String classpath : paths) {
            try (InputStream in = OrderPortraitFonts.class.getClassLoader().getResourceAsStream(classpath)) {
                if (in == null) {
                    continue;
                }
                Font font = Font.createFont(Font.TRUETYPE_FONT, in);
                GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(font);
                return font;
            } catch (FontFormatException | IOException ex) {
                log.warn("load classpath font {} failed: {}", classpath, ex.getMessage());
            }
        }
        String[] files = {
                "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
                "/usr/share/fonts/opentype/noto/NotoSansCJKsc-Regular.otf",
                "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
                "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
                "/usr/share/fonts/wqy-microhei/wqy-microhei.ttc",
                "/System/Library/Fonts/PingFang.ttc",
                "/System/Library/Fonts/STHeiti Light.ttc",
                "/Library/Fonts/Arial Unicode.ttf"
        };
        for (String file : files) {
            Path path = Path.of(file);
            if (!Files.isRegularFile(path)) {
                continue;
            }
            try (InputStream in = Files.newInputStream(path)) {
                Font font = Font.createFont(Font.TRUETYPE_FONT, in);
                GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(font);
                if (font.canDisplay('中')) {
                    return font;
                }
            } catch (FontFormatException | IOException ex) {
                log.debug("skip font file {}: {}", file, ex.getMessage());
            }
        }
        return null;
    }

    private static Font fromInstalledFamilies() {
        String[] names = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
        String[] prefer = {
                "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "微软雅黑",
                "Noto Sans CJK SC", "Noto Sans SC", "Source Han Sans SC",
                "WenQuanYi Micro Hei", "文泉驿微米黑", "STHeiti", "SimHei", "SimSun"
        };
        for (String want : prefer) {
            for (String name : names) {
                if (want.equalsIgnoreCase(name)) {
                    Font font = new Font(name, Font.PLAIN, 16);
                    if (font.canDisplay('中')) {
                        return font;
                    }
                }
            }
        }
        for (String name : names) {
            Font font = new Font(name, Font.PLAIN, 16);
            if (font.canDisplay('中') && font.canDisplay('单')) {
                return font;
            }
        }
        return null;
    }
}
