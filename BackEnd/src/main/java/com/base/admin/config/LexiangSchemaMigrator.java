package com.base.admin.config;

import com.base.admin.lexiang.LexiangDefaults;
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
@Order(Ordered.HIGHEST_PRECEDENCE + 26)
@RequiredArgsConstructor
public class LexiangSchemaMigrator implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    @Override
    public void run(ApplicationArguments args) {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS sys_lexiang_app (
                  id                     BIGINT       NOT NULL                COMMENT '固定为 1',
                  app_name               VARCHAR(64)  NOT NULL DEFAULT '乐享知识库' COMMENT '展示名',
                  token_url              VARCHAR(256) NOT NULL DEFAULT ''     COMMENT '换票地址',
                  app_key                VARCHAR(128) NOT NULL DEFAULT ''     COMMENT '乐享 AppKey',
                  app_secret             VARCHAR(256) NOT NULL DEFAULT ''     COMMENT '乐享 AppSecret',
                  enabled                TINYINT      NOT NULL DEFAULT 0      COMMENT '是否启用 1=启用 0=停用',
                  refresh_ahead_seconds  INT          NOT NULL DEFAULT 300    COMMENT '到期前多少秒换票',
                  rate_limit             INT          NOT NULL DEFAULT 20     COMMENT '频率窗口内最多换票次数',
                  rate_window_seconds    INT          NOT NULL DEFAULT 600    COMMENT '频率窗口秒数',
                  create_by              VARCHAR(50)  DEFAULT ''              COMMENT '创建者',
                  create_time            DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                  update_by              VARCHAR(50)  DEFAULT ''              COMMENT '更新者',
                  update_time            DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                  is_active              TINYINT      NOT NULL DEFAULT 1      COMMENT '是否有效 1=有效 0=已删除',
                  PRIMARY KEY (id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='乐享知识库应用凭证'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS sys_lexiang_token (
                  id                  BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
                  app_id              BIGINT        NOT NULL                COMMENT '对应 sys_lexiang_app.id',
                  access_token        VARCHAR(2048) NOT NULL DEFAULT ''     COMMENT '全站共用 access_token',
                  token_type          VARCHAR(32)   NOT NULL DEFAULT ''     COMMENT 'token 类型，文档为 Bearer',
                  expires_in          INT           NOT NULL DEFAULT 0      COMMENT '本次响应的有效秒数',
                  obtained_at         DATETIME      NULL                    COMMENT '换票成功时间',
                  expire_at           DATETIME      NULL                    COMMENT '到期时间',
                  window_started_at   DATETIME      NULL                    COMMENT '当前换票频率窗口起点',
                  window_fetch_count  INT           NOT NULL DEFAULT 0      COMMENT '当前窗口已换票次数',
                  create_by           VARCHAR(50)   DEFAULT ''              COMMENT '创建者',
                  create_time         DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                  update_by           VARCHAR(50)   DEFAULT ''              COMMENT '更新者',
                  update_time         DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                  is_active           TINYINT       NOT NULL DEFAULT 1      COMMENT '是否有效 1=有效 0=已删除',
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_lexiang_token_app (app_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='乐享全站共用 access_token'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS sys_lexiang_user (
                  id           BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
                  user_id      BIGINT      NOT NULL                COMMENT '系统用户 ID',
                  staff_id     VARCHAR(64) NOT NULL                COMMENT '乐享员工帐号，请求头 x-staff-id',
                  staff_name   VARCHAR(128) NOT NULL DEFAULT ''    COMMENT '乐享成员姓名，绑定时回填',
                  create_by    VARCHAR(50) DEFAULT ''              COMMENT '创建者',
                  create_time  DATETIME    DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                  update_by    VARCHAR(50) DEFAULT ''              COMMENT '更新者',
                  update_time  DATETIME    DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                  is_active    TINYINT     NOT NULL DEFAULT 1      COMMENT '是否有效 1=有效 0=已删除',
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_lexiang_user (user_id),
                  UNIQUE KEY uk_lexiang_staff (staff_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统用户与乐享员工帐号'
                """);
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM sys_lexiang_app WHERE id = 1", Integer.class);
        if (count == null || count == 0) {
            jdbc.update("""
                    INSERT INTO sys_lexiang_app
                      (id, app_name, token_url, app_key, app_secret, enabled,
                       refresh_ahead_seconds, rate_limit, rate_window_seconds, create_by, is_active)
                    VALUES (1, '乐享知识库', ?, '', '', 0, ?, ?, ?, 'system', 1)
                    """, LexiangDefaults.TOKEN_URL, LexiangDefaults.REFRESH_AHEAD_SECONDS,
                    LexiangDefaults.RATE_LIMIT, LexiangDefaults.RATE_WINDOW_SECONDS);
            log.info("已创建空的乐享配置，请到「系统管理 → 乐享知识库」填写 AppKey 和 AppSecret");
        }
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.SYSTEM_EXT, 280, "乐享知识库", 1, 8,
                "lexiang", "system/lexiang/index", "C", "system:lexiang:list", "BookOutlined",
                "保存乐享 AppKey / AppSecret，全站共用一张 access_token");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.SYSTEM_EXT, 281, "乐享配置保存", 280, 1,
                "", "", "F", "system:lexiang:edit", "#", "");
        jdbc.update("""
                INSERT IGNORE INTO sys_role_menu (role_id, menu_id, is_active)
                SELECT 1, menu_id, 1 FROM sys_menu WHERE menu_id IN (280, 281)
                """);
        log.info("乐享知识库配置表与菜单已同步");
    }
}
