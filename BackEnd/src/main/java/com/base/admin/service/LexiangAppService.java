package com.base.admin.service;

import com.base.admin.domain.dto.LexiangAppDTO;
import com.base.admin.domain.vo.LexiangAppVO;
import com.base.admin.exception.BusinessException;
import com.base.admin.lexiang.LexiangDefaults;
import com.base.admin.lexiang.LexiangRefreshGate;
import com.base.admin.util.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * 乐享应用凭证。全公司知识库收口只用这一行配置，密钥页面只回显脱敏值。
 */
@Service
@RequiredArgsConstructor
public class LexiangAppService {

    private final JdbcTemplate jdbc;
    private final LexiangRefreshGate refreshGate;
    private final PlatformTransactionManager transactionManager;

    public LexiangAppVO get() {
        Snapshot stored = load();
        LexiangAppVO vo = new LexiangAppVO();
        if (stored == null) {
            vo.setAppKey("");
            vo.setAppSecretMasked("");
            vo.setHasAppSecret(false);
            vo.setEnabled(0);
            vo.setTokenUrl(LexiangDefaults.TOKEN_URL);
            vo.setRateLimit(LexiangDefaults.RATE_LIMIT);
            vo.setRateWindowSeconds(LexiangDefaults.RATE_WINDOW_SECONDS);
            vo.setRefreshAheadSeconds(LexiangDefaults.REFRESH_AHEAD_SECONDS);
            return vo;
        }
        Snapshot normalized = normalize(stored);
        vo.setAppKey(normalized.appKey());
        vo.setHasAppSecret(StringUtils.hasText(normalized.appSecret()));
        vo.setAppSecretMasked(mask(normalized.appSecret()));
        vo.setEnabled(normalized.enabled());
        vo.setTokenUrl(normalized.tokenUrl());
        vo.setRateLimit(normalized.rateLimit());
        vo.setRateWindowSeconds(normalized.rateWindowSeconds());
        vo.setRefreshAheadSeconds(normalized.refreshAheadSeconds());
        return vo;
    }

    /** 业务换票使用。未启用或缺密钥时直接失败，避免打到乐享。 */
    public Snapshot requireEnabled() {
        Snapshot stored = load();
        if (stored == null || stored.enabled() != 1) {
            throw new BusinessException("乐享知识库未启用，请到「系统管理 → 乐享知识库」填写并启用");
        }
        Snapshot normalized = normalize(stored);
        if (!StringUtils.hasText(normalized.appKey()) || !StringUtils.hasText(normalized.appSecret())) {
            throw new BusinessException("请先在「系统管理 → 乐享知识库」填写 AppKey 和 AppSecret");
        }
        return normalized;
    }

    public Snapshot loadNormalized() {
        Snapshot stored = load();
        if (stored == null) {
            return new Snapshot("", "", 0, LexiangDefaults.TOKEN_URL,
                    LexiangDefaults.REFRESH_AHEAD_SECONDS, LexiangDefaults.RATE_LIMIT, LexiangDefaults.RATE_WINDOW_SECONDS);
        }
        return normalize(stored);
    }

    public void save(LexiangAppDTO dto) {
        refreshGate.run(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> saveLocked(dto)));
    }

    private void saveLocked(LexiangAppDTO dto) {
        String key = dto.getAppKey().trim();
        Snapshot current = load();
        String secret = StringUtils.hasText(dto.getAppSecret())
                ? dto.getAppSecret().trim()
                : safe(current == null ? null : current.appSecret());
        if (!StringUtils.hasText(secret)) {
            throw new BusinessException("请填写 AppSecret");
        }
        int enabled = dto.getEnabled() != null && dto.getEnabled() == 1 ? 1 : 0;
        String user = SecurityUtils.getCurrentUsername();
        boolean credentialChanged = current != null
                && (!key.equals(safe(current.appKey())) || !secret.equals(safe(current.appSecret())));
        if (current == null) {
            jdbc.update("""
                    INSERT INTO sys_lexiang_app
                      (id, app_name, token_url, app_key, app_secret, enabled,
                       refresh_ahead_seconds, rate_limit, rate_window_seconds, create_by, is_active)
                    VALUES (1, '乐享知识库', ?, ?, ?, ?, ?, ?, ?, ?, 1)
                    """, LexiangDefaults.TOKEN_URL, key, secret, enabled,
                    LexiangDefaults.REFRESH_AHEAD_SECONDS, LexiangDefaults.RATE_LIMIT,
                    LexiangDefaults.RATE_WINDOW_SECONDS, user);
        } else {
            jdbc.update("""
                    UPDATE sys_lexiang_app
                    SET app_key = ?, app_secret = ?, enabled = ?, update_by = ?, is_active = 1
                    WHERE id = 1
                    """, key, secret, enabled, user);
        }
        if (credentialChanged) {
            jdbc.update("""
                    UPDATE sys_lexiang_token
                    SET access_token = '', token_type = '', expires_in = 0,
                        obtained_at = NULL, expire_at = NULL, update_by = ?
                    WHERE app_id = 1
                    """, user);
        }
    }

    private Snapshot load() {
        return jdbc.query("""
                SELECT app_key, app_secret, enabled, token_url,
                       refresh_ahead_seconds, rate_limit, rate_window_seconds
                FROM sys_lexiang_app WHERE id = 1 AND is_active = 1
                """, rs -> {
            if (!rs.next()) {
                return null;
            }
            return new Snapshot(
                    rs.getString("app_key"),
                    rs.getString("app_secret"),
                    rs.getInt("enabled"),
                    rs.getString("token_url"),
                    rs.getInt("refresh_ahead_seconds"),
                    rs.getInt("rate_limit"),
                    rs.getInt("rate_window_seconds"));
        });
    }

    private static Snapshot normalize(Snapshot stored) {
        String tokenUrl = StringUtils.hasText(stored.tokenUrl()) ? stored.tokenUrl().trim() : LexiangDefaults.TOKEN_URL;
        int ahead = stored.refreshAheadSeconds() >= 0 ? stored.refreshAheadSeconds() : LexiangDefaults.REFRESH_AHEAD_SECONDS;
        int limit = stored.rateLimit() > 0 ? stored.rateLimit() : LexiangDefaults.RATE_LIMIT;
        int window = stored.rateWindowSeconds() > 0 ? stored.rateWindowSeconds() : LexiangDefaults.RATE_WINDOW_SECONDS;
        return new Snapshot(safe(stored.appKey()), safe(stored.appSecret()), stored.enabled(), tokenUrl, ahead, limit, window);
    }

    static String mask(String secret) {
        if (!StringUtils.hasText(secret)) {
            return "";
        }
        String value = secret.trim();
        if (value.length() <= 8) {
            return "****";
        }
        return value.substring(0, 4) + "****" + value.substring(value.length() - 4);
    }

    private static String safe(String raw) {
        return raw == null ? "" : raw.trim();
    }

    public record Snapshot(
            String appKey,
            String appSecret,
            int enabled,
            String tokenUrl,
            int refreshAheadSeconds,
            int rateLimit,
            int rateWindowSeconds) {
    }
}
