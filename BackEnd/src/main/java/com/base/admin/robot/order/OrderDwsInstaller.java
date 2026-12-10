package com.base.admin.robot.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * ECS 上缺少 dws 时，下载官方 Linux 发行包并安装到 {@code /opt/xby-admin/bin/dws}。
 */
@Slf4j
@Component
public class OrderDwsInstaller {

    private static final String VERSION = "v1.0.72";
    private static final String GITHUB_REPO = "DingTalk-Real-AI/dingtalk-workspace-cli";
    private static final Object LOCK = new Object();

    private final ObjectMapper objectMapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public OrderDwsInstaller(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 若目标已存在则直接返回；Linux 上缺失时尝试安装。失败返回 null。
     */
    public String ensureInstalled() {
        if (!isLinux()) {
            return null;
        }
        synchronized (LOCK) {
            Path existing = firstExisting();
            if (existing != null) {
                return existing.toAbsolutePath().normalize().toString();
            }
            try {
                Path target = installTarget();
                Files.createDirectories(target.getParent());
                Path archive = Files.createTempFile("dws-linux-", ".tar.gz");
                try {
                    downloadArchive(archive);
                    Path extracted = extractBinary(archive);
                    Files.copy(extracted, target, StandardCopyOption.REPLACE_EXISTING);
                    makeExecutable(target);
                    log.info("installed dws at {}", target);
                    return target.toAbsolutePath().normalize().toString();
                } finally {
                    Files.deleteIfExists(archive);
                }
            } catch (Exception ex) {
                log.warn("auto install dws failed: {}", ex.getMessage());
                return null;
            }
        }
    }

    private Path firstExisting() {
        for (Path p : new Path[]{
                Path.of("/opt/xby-admin/bin/dws"),
                Path.of("/usr/local/bin/dws"),
                Path.of(System.getProperty("user.home", "/root"), ".local", "bin", "dws")
        }) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    private Path installTarget() {
        Path preferred = Path.of("/opt/xby-admin/bin/dws");
        try {
            Files.createDirectories(preferred.getParent());
            if (Files.isWritable(preferred.getParent())) {
                return preferred;
            }
        } catch (Exception ignored) {
            // fall through
        }
        return Path.of(System.getProperty("user.home", "/root"), ".local", "bin", "dws");
    }

    private void downloadArchive(Path dest) throws Exception {
        String asset = "dws-linux-" + arch() + ".tar.gz";
        // 国内机器访问 GitHub 经常被重置，优先走 Gitee 镜像
        try {
            String gitee = giteeAssetUrl(asset);
            if (StringUtils.hasText(gitee)) {
                download(gitee, dest);
                if (Files.size(dest) > 100_000) {
                    return;
                }
            }
        } catch (Exception ex) {
            log.warn("gitee dws download failed, try github: {}", ex.getMessage());
        }
        String github = "https://github.com/" + GITHUB_REPO + "/releases/download/" + VERSION + "/" + asset;
        download(github, dest);
        if (Files.size(dest) < 100_000) {
            throw new IllegalStateException("dws 安装包过小，下载失败");
        }
    }

    private String giteeAssetUrl(String asset) throws Exception {
        String api = "https://gitee.com/api/v5/repos/" + GITHUB_REPO + "/releases/tags/" + VERSION;
        HttpRequest req = HttpRequest.newBuilder(URI.create(api))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", "xby-admin")
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 300) {
            return "";
        }
        JsonNode root = objectMapper.readTree(resp.body());
        JsonNode assets = root.path("assets");
        if (assets.isArray()) {
            for (JsonNode a : assets) {
                if (asset.equals(a.path("name").asText())) {
                    return a.path("browser_download_url").asText("");
                }
            }
        }
        return "";
    }

    private void download(String url, Path dest) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(3))
                .header("User-Agent", "xby-admin")
                .GET()
                .build();
        HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() >= 300) {
            throw new IllegalStateException("下载失败 HTTP " + resp.statusCode() + " " + url);
        }
        try (InputStream in = resp.body()) {
            Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private Path extractBinary(Path archive) throws Exception {
        Path dir = Files.createTempDirectory("dws-extract-");
        ProcessBuilder pb = new ProcessBuilder("tar", "-xzf", archive.toAbsolutePath().toString(),
                "-C", dir.toAbsolutePath().toString());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        boolean finished = p.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            p.destroyForcibly();
            throw new IllegalStateException("解压 dws 超时");
        }
        if (p.exitValue() != 0) {
            throw new IllegalStateException("解压 dws 失败 exit=" + p.exitValue());
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile)
                    .filter(f -> "dws".equals(f.getFileName().toString()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("安装包中没有 dws"));
        }
    }

    private static void makeExecutable(Path target) {
        try {
            Set<PosixFilePermission> perms = EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
                    PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE,
                    PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE);
            Files.setPosixFilePermissions(target, perms);
        } catch (Exception ex) {
            target.toFile().setExecutable(true, false);
        }
    }

    private static boolean isLinux() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("linux");
    }

    private static String arch() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (arch.contains("aarch64") || arch.contains("arm64")) {
            return "arm64";
        }
        return "amd64";
    }
}
