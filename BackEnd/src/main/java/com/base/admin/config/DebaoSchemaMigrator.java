package com.base.admin.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 27)
@RequiredArgsConstructor
public class DebaoSchemaMigrator implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    @Override
    public void run(ApplicationArguments args) {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS sys_debao_app (
                  id             BIGINT       NOT NULL                COMMENT '固定为 1',
                  client_id      VARCHAR(128) NOT NULL DEFAULT ''     COMMENT '企得宝开放平台 clientId',
                  client_secret  VARCHAR(256) NOT NULL DEFAULT ''     COMMENT '企得宝开放平台 client secret',
                  random_number  VARCHAR(128) NOT NULL DEFAULT ''     COMMENT '企得宝开放平台 random_number',
                  gateway_env    VARCHAR(16)  NOT NULL DEFAULT 'test' COMMENT '默认网关环境 test/prod',
                  enabled        TINYINT      NOT NULL DEFAULT 0      COMMENT '是否启用 1=启用 0=停用',
                  create_by      VARCHAR(50)  DEFAULT ''              COMMENT '创建者',
                  create_time    DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                  update_by      VARCHAR(50)  DEFAULT ''              COMMENT '更新者',
                  update_time    DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                  is_active      TINYINT      NOT NULL DEFAULT 1      COMMENT '是否有效 1=有效 0=已删除',
                  PRIMARY KEY (id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='企得宝(7debao)开放平台应用凭证'
                """);
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM sys_debao_app WHERE id = 1", Integer.class);
        if (count == null || count == 0) {
            jdbc.update("""
                    INSERT INTO sys_debao_app
                      (id, client_id, client_secret, random_number, gateway_env, enabled, create_by, is_active)
                    VALUES (1, '', '', '', 'test', 0, 'system', 1)
                    """);
            log.info("已创建空的企得宝配置，请到「系统管理 → 企得宝开放平台」填写凭证");
        }
        ensureColumn("sys_debao_app", "shop_id", """
                ALTER TABLE sys_debao_app
                  ADD COLUMN shop_id BIGINT NULL COMMENT '默认自建店 shopId（orders.save）'
                  AFTER enabled
                """);
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.SYSTEM_EXT, 282, "企得宝开放平台", 1, 9,
                "debao", "system/debao/index", "C", "system:debao:list", "ShopOutlined",
                "保存企得宝 client_id / client_secret / random_number，online-kf 调试页共用");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.SYSTEM_EXT, 283, "企得宝配置保存", 282, 1,
                "", "", "F", "system:debao:edit", "#", "");
        jdbc.update("""
                INSERT IGNORE INTO sys_role_menu (role_id, menu_id, is_active)
                SELECT 1, menu_id, 1 FROM sys_menu WHERE menu_id IN (282, 283)
                """);
        log.info("企得宝配置表与菜单已同步");
    }

    private void ensureColumn(String table, String column, String ddl) {
        Integer cnt = jdbc.queryForObject("""
                SELECT COUNT(1) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?
                """, Integer.class, table, column);
        if (cnt == null || cnt == 0) {
            jdbc.execute(ddl);
        }
    }
}
