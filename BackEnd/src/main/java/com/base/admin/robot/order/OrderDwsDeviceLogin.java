package com.base.admin.robot.order;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 生产机没有浏览器。登录失效时拉起设备码，把手机能打开的授权地址留下来。
 * 登录输出里可能有凭证，这里只保留地址和短码。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderDwsDeviceLogin {

    private static final Pattern CODE = Pattern.compile("\\b([A-Z0-9]{4}-[A-Z0-9]{4})\\b");
    private static final Pattern URL = Pattern.compile("https://[^\\s\"']+");
    private static final String PROFILE = "ding201bf61ca671af8b:806734921";
    private static final long FRESH_MS = 12 * 60_000L;

    private final OrderImportProperties properties;
    private final OrderGroupChatPullService chatPullService;

    private Process process;
    private String url = "";
    private String code = "";
    private long startedAt;

    public record Prompt(String url, String code) {
        boolean ready() {
            return StringUtils.hasText(url);
        }
    }

    public synchronized Prompt ensurePrompt() {
        if (fresh() && StringUtils.hasText(url)) {
            return new Prompt(url, code);
        }
        stop();
        start();
        waitForPrompt();
        return new Prompt(url, code);
    }

    public synchronized void clearIfDone() {
        if (process != null && !process.isAlive()) {
            process = null;
            url = "";
            code = "";
            startedAt = 0;
        }
    }

    @PreDestroy
    public synchronized void stop() {
        if (process != null && process.isAlive()) {
            process.destroy();
        }
        process = null;
        url = "";
        code = "";
        startedAt = 0;
    }

    private boolean fresh() {
        return process != null && process.isAlive() && startedAt > 0
                && System.currentTimeMillis() - startedAt < FRESH_MS;
    }

    private void start() {
        String dws = chatPullService.resolveDwsExecutable();
        if (!StringUtils.hasText(dws)) {
            return;
        }
        List<String> command = new ArrayList<>();
        command.add(dws);
        command.add("auth");
        command.add("login");
        command.add("--device");
        command.add("--recommend");
        command.add("--no-browser");
        command.add("--profile");
        command.add(StringUtils.hasText(properties.getChatPullProfile())
                ? properties.getChatPullProfile().trim() : PROFILE);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        String home = StringUtils.hasText(properties.getChatPullHome())
                ? properties.getChatPullHome().trim() : "/root";
        builder.environment().put("HOME", home);
        builder.environment().put("USERPROFILE", home);
        try {
            process = builder.start();
            startedAt = System.currentTimeMillis();
            Thread reader = new Thread(this::read, "dws-device-login");
            reader.setDaemon(true);
            reader.start();
            log.info("dws device login started");
        } catch (Exception ex) {
            log.warn("dws device login start failed: {}", ex.getMessage());
            process = null;
        }
    }

    private void read() {
        Process current = process;
        if (current == null) {
            return;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                accept(line);
            }
        } catch (Exception ex) {
            log.warn("dws device login read failed: {}", ex.getMessage());
        }
    }

    synchronized void accept(String line) {
        Prompt prompt = parse(line);
        if (StringUtils.hasText(prompt.url())) {
            url = prompt.url();
        }
        if (StringUtils.hasText(prompt.code())) {
            code = prompt.code();
        }
    }

    private void waitForPrompt() {
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            if (StringUtils.hasText(url)) {
                return;
            }
            try {
                Thread.sleep(300);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    static Prompt parse(String raw) {
        if (!StringUtils.hasText(raw)) {
            return new Prompt("", "");
        }
        String foundUrl = "";
        Matcher urls = URL.matcher(raw);
        while (urls.find()) {
            String candidate = urls.group();
            if (candidate.contains("login.dingtalk.com")
                    || candidate.contains("open-dev.dingtalk.com")
                    || candidate.contains("oauth2/device")) {
                foundUrl = candidate;
                if (candidate.contains("user_code=") || candidate.contains("userCode=")) {
                    break;
                }
            }
        }
        String foundCode = "";
        Matcher codes = CODE.matcher(raw);
        if (codes.find()) {
            foundCode = codes.group(1);
        }
        return new Prompt(foundUrl, foundCode);
    }
}
