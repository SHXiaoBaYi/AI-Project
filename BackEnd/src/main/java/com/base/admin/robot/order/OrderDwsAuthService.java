package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 生产机上的钉钉个人登录。撤回订阅靠这份登录，不靠机器人自己的应用凭证。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderDwsAuthService {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final OrderImportProperties properties;
    private final OrderGroupChatPullService chatPullService;

    public record Status(boolean authenticated, String reason) {
    }

    public Status check() {
        if (!properties.isChatPullEnabled()) {
            return new Status(false, "群消息读取已关闭");
        }
        String dws = chatPullService.resolveDwsExecutable();
        if (!StringUtils.hasText(dws)) {
            return new Status(false, "生产机没有钉钉命令");
        }
        String raw = run(dws, List.of("auth", "status", "--format", "json"));
        return parse(raw);
    }

    static Status parse(String raw) {
        if (!StringUtils.hasText(raw)) {
            return new Status(false, "读不到登录状态");
        }
        String text = raw.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return new Status(false, "登录状态不是可识别的结果");
        }
        try {
            JsonNode node = JSON.readTree(text.substring(start, end + 1));
            boolean ok = node.path("authenticated").asBoolean(false);
            if (ok) {
                return new Status(true, "");
            }
            String reason = node.path("reason").asText("");
            if ("token_refresh_failed".equals(reason)) {
                return new Status(false, "登录已失效，需要重新授权");
            }
            if (StringUtils.hasText(reason)) {
                return new Status(false, "登录不可用");
            }
            return new Status(false, "尚未登录");
        } catch (Exception ex) {
            return new Status(false, "登录状态读失败");
        }
    }

    static boolean asksStatus(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String body = text.trim().replace(" ", "").replace("　", "");
        return body.contains("登录状态")
                || body.contains("登录失效")
                || body.contains("订阅状态")
                || body.contains("撤回监听");
    }

    String run(String dws, List<String> args) {
        List<String> command = new ArrayList<>();
        command.add(dws);
        command.addAll(args);
        if (StringUtils.hasText(properties.getChatPullProfile())) {
            command.add("--profile");
            command.add(properties.getChatPullProfile().trim());
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        enrich(builder);
        try {
            Process process = builder.start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = process.getInputStream()) {
                in.transferTo(out);
            }
            if (!process.waitFor(25, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "";
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (Exception ex) {
            log.warn("dws command failed: {}", ex.getMessage());
            return "";
        }
    }

    private void enrich(ProcessBuilder builder) {
        Map<String, String> env = builder.environment();
        String home = firstNonBlank(properties.getChatPullHome(), System.getProperty("user.home"),
                System.getenv("HOME"), System.getenv("USERPROFILE"));
        if (StringUtils.hasText(home)) {
            env.put("HOME", home);
            env.put("USERPROFILE", home);
        }
        String path = env.getOrDefault("PATH", env.getOrDefault("Path", ""));
        String bin = Path.of("/opt/xby-admin/bin").toString();
        if (Files.isDirectory(Path.of(bin))) {
            String joined = bin + java.io.File.pathSeparator + path;
            env.put("PATH", joined);
            env.put("Path", joined);
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return "";
    }

    static String safeReason(String reason) {
        if (!StringUtils.hasText(reason)) {
            return "";
        }
        String text = reason.trim();
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("token") || lower.contains("secret") || lower.contains("password")) {
            return "登录不可用";
        }
        return text.length() > 80 ? text.substring(0, 80) : text;
    }
}
