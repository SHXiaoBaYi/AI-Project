package com.base.admin.service;

import com.base.admin.domain.dto.LexiangAppDTO;
import com.base.admin.domain.vo.LexiangAppVO;
import com.base.admin.domain.vo.LexiangProbeVO;
import com.base.admin.exception.BusinessException;
import com.base.admin.lexiang.LexiangAccess;
import com.base.admin.lexiang.LexiangDefaults;
import com.base.admin.lexiang.LexiangRefreshGate;
import com.base.admin.lexiang.LexiangTokenPolicy;
import com.base.admin.lexiang.LexiangTokenPolicy.Decision;
import com.base.admin.lexiang.LexiangTokenPolicy.Window;
import com.base.admin.service.LexiangAppService.Snapshot;
import com.base.admin.util.SecurityUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 全站共用一张乐享 access_token。多人同时访问只读缓存；到期由这里单飞换票，并守住 20 次/10 分钟。
 * 后续知识库检索只调 {@link #requireAccess()}，不要自己保存或刷新 token。
 */
@Slf4j
@Service
public class LexiangTokenService {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate jdbc;
    private final LexiangAppService appService;
    private final LexiangRefreshGate refreshGate;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public LexiangTokenService(JdbcTemplate jdbc, LexiangAppService appService, LexiangRefreshGate refreshGate) {
        this.jdbc = jdbc;
        this.appService = appService;
        this.refreshGate = refreshGate;
    }

    public LexiangAccess requireAccess() {
        return refreshGate.call(() -> {
            Snapshot app = appService.requireEnabled();
            Cached cached = loadCached();
            LocalDateTime now = LocalDateTime.now();
            Decision decision = LexiangTokenPolicy.decide(
                    now,
                    cached == null ? null : cached.expireAt(),
                    app.refreshAheadSeconds(),
                    cached == null ? null : cached.windowStartedAt(),
                    cached == null ? 0 : cached.windowFetchCount(),
                    app.rateLimit(),
                    app.rateWindowSeconds());
            if (decision == Decision.USE) {
                if (cached == null || !StringUtils.hasText(cached.accessToken())) {
                    throw new BusinessException("乐享 access_token 不可用，请到「系统管理 → 乐享知识库」重新测试连通");
                }
                return new LexiangAccess(cached.tokenType(), cached.accessToken(), cached.expireAt());
            }
            if (decision == Decision.REJECT) {
                throw new BusinessException(rateLimitMessage(app));
            }
            Fetched fetched = exchange(app.tokenUrl(), app.appKey(), app.appSecret());
            Cached saved = persist(cached, fetched, app.rateWindowSeconds());
            return new LexiangAccess(saved.tokenType(), saved.accessToken(), saved.expireAt());
        });
    }

    /** 乐享返回 401 时丢掉缓存票，立刻再换一张。仍受 20 次/10 分钟限制。 */
    public LexiangAccess forceRefresh() {
        return refreshGate.call(() -> {
            Snapshot app = appService.requireEnabled();
            Cached cached = loadCached();
            LocalDateTime now = LocalDateTime.now();
            if (LexiangTokenPolicy.rateLimited(now,
                    cached == null ? null : cached.windowStartedAt(),
                    cached == null ? 0 : cached.windowFetchCount(),
                    app.rateLimit(), app.rateWindowSeconds())) {
                throw new BusinessException(rateLimitMessage(app));
            }
            Fetched fetched = exchange(app.tokenUrl(), app.appKey(), app.appSecret());
            Cached saved = persist(cached, fetched, app.rateWindowSeconds());
            return new LexiangAccess(saved.tokenType(), saved.accessToken(), saved.expireAt());
        });
    }

    public LexiangProbeVO probe(LexiangAppDTO dto) {
        String key = dto.getAppKey() == null ? "" : dto.getAppKey().trim();
        String submittedSecret = StringUtils.hasText(dto.getAppSecret()) ? dto.getAppSecret().trim() : "";
        if (!StringUtils.hasText(key)) {
            throw new BusinessException("请填写 AppKey 和 AppSecret");
        }
        return refreshGate.call(() -> {
            Snapshot stored = appService.loadNormalized();
            String secret = StringUtils.hasText(submittedSecret) ? submittedSecret : stored.appSecret();
            if (!StringUtils.hasText(secret)) {
                throw new BusinessException("请填写 AppKey 和 AppSecret");
            }
            boolean sameSaved = key.equals(stored.appKey()) && secret.equals(stored.appSecret()) && StringUtils.hasText(stored.appKey());
            Cached cached = loadCached();
            LocalDateTime now = LocalDateTime.now();
            if (sameSaved && LexiangTokenPolicy.rateLimited(now,
                    cached == null ? null : cached.windowStartedAt(),
                    cached == null ? 0 : cached.windowFetchCount(),
                    stored.rateLimit(), stored.rateWindowSeconds())) {
                throw new BusinessException(rateLimitMessage(stored));
            }
            Fetched fetched = exchange(stored.tokenUrl(), key, secret);
            if (sameSaved) {
                persist(cached, fetched, stored.rateWindowSeconds());
            }
            LexiangProbeVO vo = new LexiangProbeVO();
            vo.setTokenType(fetched.tokenType());
            vo.setExpiresIn(fetched.expiresIn());
            vo.setExpireAt(format(fetched.expireAt()));
            vo.setCached(sameSaved);
            return vo;
        });
    }

    public void fillStatus(LexiangAppVO vo) {
        Cached cached = loadCached();
        int windowSeconds = vo.getRateWindowSeconds() == null ? LexiangDefaults.RATE_WINDOW_SECONDS : vo.getRateWindowSeconds();
        int ahead = vo.getRefreshAheadSeconds() == null ? LexiangDefaults.REFRESH_AHEAD_SECONDS : vo.getRefreshAheadSeconds();
        LocalDateTime now = LocalDateTime.now();
        vo.setWindowFetchCount(LexiangTokenPolicy.effectiveFetchCount(
                now,
                cached == null ? null : cached.windowStartedAt(),
                cached == null ? 0 : cached.windowFetchCount(),
                windowSeconds));
        if (cached == null || !StringUtils.hasText(cached.accessToken()) || cached.expireAt() == null) {
            vo.setTokenState("NONE");
            vo.setTokenType("");
            vo.setExpireAt("");
            vo.setObtainedAt("");
            return;
        }
        vo.setTokenType(cached.tokenType());
        vo.setExpireAt(format(cached.expireAt()));
        vo.setObtainedAt(format(cached.obtainedAt()));
        if (!now.isBefore(cached.expireAt())) {
            vo.setTokenState("EXPIRED");
        } else if (!cached.expireAt().isAfter(now.plusSeconds(Math.max(ahead, 0)))) {
            vo.setTokenState("EXPIRING");
        } else {
            vo.setTokenState("VALID");
        }
    }

    private Fetched exchange(String tokenUrl, String appKey, String appSecret) {
        String url = StringUtils.hasText(tokenUrl) ? tokenUrl.trim() : LexiangDefaults.TOKEN_URL;
        ObjectNode body = mapper.createObjectNode();
        body.put("grant_type", LexiangDefaults.GRANT_TYPE);
        body.put("app_key", appKey);
        body.put("app_secret", appSecret);
        String json;
        try {
            json = mapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new BusinessException("乐享换票请求组装失败");
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", LexiangDefaults.CONTENT_TYPE)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException("乐享换票被中断");
        } catch (Exception e) {
            log.warn("乐享换票请求失败: {}", e.getMessage());
            throw new BusinessException("乐享换票请求失败：" + (StringUtils.hasText(e.getMessage()) ? e.getMessage() : "网络异常"));
        }
        return parse(response.statusCode(), response.body());
    }

    private Fetched parse(int status, String raw) {
        String body = raw == null ? "" : raw;
        JsonNode root;
        try {
            root = body.isBlank() ? mapper.createObjectNode() : mapper.readTree(body);
        } catch (Exception e) {
            log.warn("乐享换票响应不是 JSON status={}", status);
            throw new BusinessException("乐享换票失败：HTTP " + status);
        }
        String token = root.path("access_token").asText("");
        if (status / 100 != 2 || !StringUtils.hasText(token)) {
            String msg = firstText(root);
            log.warn("乐享换票失败 status={} msg={}", status, msg);
            throw new BusinessException("乐享换票失败" + (StringUtils.hasText(msg) ? "：" + msg : "：HTTP " + status));
        }
        int expiresIn = root.path("expires_in").asInt(LexiangDefaults.EXPIRES_IN_FALLBACK);
        if (expiresIn <= 0) {
            expiresIn = LexiangDefaults.EXPIRES_IN_FALLBACK;
        }
        String tokenType = root.path("token_type").asText("Bearer");
        if (!StringUtils.hasText(tokenType)) {
            tokenType = "Bearer";
        }
        LocalDateTime obtainedAt = LocalDateTime.now();
        log.info("乐享换票成功 expiresIn={}", expiresIn);
        return new Fetched(token.trim(), tokenType.trim(), expiresIn, obtainedAt, obtainedAt.plusSeconds(expiresIn));
    }

    private Cached persist(Cached previous, Fetched fetched, int rateWindowSeconds) {
        Window window = LexiangTokenPolicy.nextWindow(
                fetched.obtainedAt(),
                previous == null ? null : previous.windowStartedAt(),
                previous == null ? 0 : previous.windowFetchCount(),
                rateWindowSeconds);
        String user = SecurityUtils.getCurrentUsername();
        jdbc.update("""
                INSERT INTO sys_lexiang_token
                  (app_id, access_token, token_type, expires_in, obtained_at, expire_at,
                   window_started_at, window_fetch_count, create_by, update_by, is_active)
                VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                ON DUPLICATE KEY UPDATE
                  access_token = VALUES(access_token),
                  token_type = VALUES(token_type),
                  expires_in = VALUES(expires_in),
                  obtained_at = VALUES(obtained_at),
                  expire_at = VALUES(expire_at),
                  window_started_at = VALUES(window_started_at),
                  window_fetch_count = VALUES(window_fetch_count),
                  update_by = VALUES(update_by),
                  is_active = 1
                """,
                fetched.accessToken(),
                fetched.tokenType(),
                fetched.expiresIn(),
                Timestamp.valueOf(fetched.obtainedAt()),
                Timestamp.valueOf(fetched.expireAt()),
                Timestamp.valueOf(window.startedAt()),
                window.fetchCount(),
                user,
                user);
        return new Cached(fetched.accessToken(), fetched.tokenType(), fetched.expiresIn(),
                fetched.obtainedAt(), fetched.expireAt(), window.startedAt(), window.fetchCount());
    }

    private Cached loadCached() {
        return jdbc.query("""
                SELECT access_token, token_type, expires_in, obtained_at, expire_at,
                       window_started_at, window_fetch_count
                FROM sys_lexiang_token WHERE app_id = 1 AND is_active = 1
                """, rs -> {
            if (!rs.next()) {
                return null;
            }
            return new Cached(
                    rs.getString("access_token"),
                    rs.getString("token_type"),
                    rs.getInt("expires_in"),
                    time(rs.getTimestamp("obtained_at")),
                    time(rs.getTimestamp("expire_at")),
                    time(rs.getTimestamp("window_started_at")),
                    rs.getInt("window_fetch_count"));
        });
    }

    private static String rateLimitMessage(Snapshot app) {
        int seconds = app.rateWindowSeconds();
        String window = seconds > 0 && seconds % 60 == 0 ? (seconds / 60) + " 分钟" : seconds + " 秒";
        return "乐享换票已达 " + app.rateLimit() + " 次/" + window + "，请稍后再试";
    }

    private static String firstText(JsonNode root) {
        for (String field : new String[]{"errmsg", "msg", "message", "error_description", "error"}) {
            String text = root.path(field).asText("");
            if (StringUtils.hasText(text) && !"null".equals(text)) {
                return text.trim();
            }
        }
        return "";
    }

    private static LocalDateTime time(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private static String format(LocalDateTime time) {
        return time == null ? "" : TIME.format(time);
    }

    private record Cached(
            String accessToken,
            String tokenType,
            int expiresIn,
            LocalDateTime obtainedAt,
            LocalDateTime expireAt,
            LocalDateTime windowStartedAt,
            int windowFetchCount) {
    }

    private record Fetched(
            String accessToken,
            String tokenType,
            int expiresIn,
            LocalDateTime obtainedAt,
            LocalDateTime expireAt) {
    }
}
