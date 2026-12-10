package com.base.admin.service;

import com.base.admin.domain.dto.DebaoAppDTO;
import com.base.admin.domain.dto.OnlineKfDebaoTestDTO;
import com.base.admin.domain.vo.DebaoAppVO;
import com.base.admin.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 企得宝(7debao)开放平台应用凭证配置。全站共用一行（id=1），
 * 凭证只存库不回显原文，也不打日志。online-kf 调试页测试连接时凭证留空即回退到这里。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DebaoAppService {

    private static final String DEFAULT_GATEWAY_ENV = "test";

    private final JdbcTemplate jdbc;

    public record Stored(String clientId, String clientSecret, String randomNumber, String gatewayEnv,
                         Integer enabled, Long shopId) {
    }

    public DebaoAppVO get() {
        Stored stored = loadStored();
        DebaoAppVO vo = new DebaoAppVO();
        if (stored == null) {
            vo.setClientId("");
            vo.setClientSecretMasked("");
            vo.setHasClientSecret(false);
            vo.setRandomNumber("");
            vo.setGatewayEnv(DEFAULT_GATEWAY_ENV);
            vo.setEnabled(0);
            return vo;
        }
        vo.setClientId(stored.clientId() == null ? "" : stored.clientId());
        vo.setHasClientSecret(StringUtils.hasText(stored.clientSecret()));
        vo.setClientSecretMasked(mask(stored.clientSecret()));
        vo.setRandomNumber(stored.randomNumber() == null ? "" : stored.randomNumber());
        vo.setGatewayEnv(StringUtils.hasText(stored.gatewayEnv()) ? stored.gatewayEnv() : DEFAULT_GATEWAY_ENV);
        vo.setEnabled(stored.enabled() == null ? 0 : stored.enabled());
        return vo;
    }

    public void save(DebaoAppDTO dto) {
        ensureRow();
        jdbc.update("""
                UPDATE sys_debao_app
                   SET client_id = ?,
                       client_secret = CASE WHEN ? IS NOT NULL AND ? <> '' THEN ? ELSE client_secret END,
                       random_number = ?,
                       gateway_env = ?,
                       enabled = ?,
                       update_by = 'system'
                 WHERE id = 1 AND is_active = 1
                """,
                dto.getClientId().trim(),
                dto.getClientSecret(), dto.getClientSecret(),
                StringUtils.hasText(dto.getClientSecret()) ? dto.getClientSecret().trim() : null,
                dto.getRandomNumber() == null ? "" : dto.getRandomNumber().trim(),
                normalizeEnv(dto.getGatewayEnv()),
                dto.getEnabled() == null ? 0 : dto.getEnabled());
        log.info("企得宝配置已更新，client_id={}，是否启用={}", dto.getClientId().trim(), dto.getEnabled());
    }

    /**
     * 测试连接的凭证解析：请求里带了就用请求里的（页面现场粘贴场景），
     * 留空则回退到已保存配置（online-kf 调试页场景）。
     */
    public void resolveForTest(OnlineKfDebaoTestDTO dto) {
        Stored stored = loadStored();
        if (!StringUtils.hasText(dto.getClientId()) && stored != null && StringUtils.hasText(stored.clientId())) {
            dto.setClientId(stored.clientId());
        }
        if (!StringUtils.hasText(dto.getClientSecret()) && stored != null && StringUtils.hasText(stored.clientSecret())) {
            dto.setClientSecret(stored.clientSecret());
        }
        if (!StringUtils.hasText(dto.getEnv())) {
            if (StringUtils.hasText(dto.getClientId()) && dto.getClientId().equals(
                    stored == null ? null : stored.clientId()) && stored != null && StringUtils.hasText(stored.gatewayEnv())) {
                dto.setEnv(stored.gatewayEnv());
            } else {
                dto.setEnv(DEFAULT_GATEWAY_ENV);
            }
        }
    }

    /**
     * 取已保存的企得宝凭证；未保存或缺少凭证时报业务异常。
     */
    public Stored requireStored() {
        Stored stored = loadStored();
        if (stored == null || !StringUtils.hasText(stored.clientId()) || !StringUtils.hasText(stored.clientSecret())) {
            throw new BusinessException("企得宝配置未保存或缺少凭证，请先到「系统管理 → 企得宝开放平台」保存 client_id / client_secret");
        }
        return stored;
    }

    private Stored loadStored() {
        try {
            return jdbc.query("""
                    SELECT client_id, client_secret, random_number, gateway_env, enabled, shop_id
                      FROM sys_debao_app
                     WHERE id = 1 AND is_active = 1
                    """, rs -> {
                if (!rs.next()) {
                    return null;
                }
                long shop = rs.getLong("shop_id");
                Long shopId = rs.wasNull() ? null : shop;
                return new Stored(
                        rs.getString("client_id"),
                        rs.getString("client_secret"),
                        rs.getString("random_number"),
                        rs.getString("gateway_env"),
                        rs.getInt("enabled"),
                        shopId);
            });
        } catch (Exception e) {
            // shop_id 列尚未迁移时回退旧查询
            try {
                return jdbc.query("""
                        SELECT client_id, client_secret, random_number, gateway_env, enabled
                          FROM sys_debao_app
                         WHERE id = 1 AND is_active = 1
                        """, rs -> rs.next() ? new Stored(
                        rs.getString("client_id"),
                        rs.getString("client_secret"),
                        rs.getString("random_number"),
                        rs.getString("gateway_env"),
                        rs.getInt("enabled"),
                        null) : null);
            } catch (Exception ex) {
                log.warn("读取企得宝配置失败，按未配置处理：{}", ex.getMessage());
                return null;
            }
        }
    }

    private void ensureRow() {
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM sys_debao_app WHERE id = 1", Integer.class);
        if (count == null || count == 0) {
            jdbc.update("""
                    INSERT INTO sys_debao_app (id, client_id, client_secret, random_number, gateway_env, enabled, create_by, is_active)
                    VALUES (1, '', '', '', ?, 0, 'system', 1)
                    """, DEFAULT_GATEWAY_ENV);
        }
    }

    private static String normalizeEnv(String env) {
        return "prod".equalsIgnoreCase(env) ? "prod" : DEFAULT_GATEWAY_ENV;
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
}
