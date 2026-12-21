package com.base.admin.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 机器人多意图：会话 / 意图注册 / 消息流水 / 链接监控。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 28)
@RequiredArgsConstructor
public class RobotSchemaMigrator implements ApplicationRunner {

    private final JdbcTemplate jdbc;

    @Override
    public void run(ApplicationArguments args) {
        createTables();
        seedIntents();
        ensureMenus();
        log.info("机器人多意图表与菜单已同步");
    }

    private void createTables() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_intent (
                  id              BIGINT       NOT NULL AUTO_INCREMENT,
                  intent_code     VARCHAR(64)  NOT NULL,
                  intent_name     VARCHAR(100) NOT NULL DEFAULT '',
                  enabled         TINYINT      NOT NULL DEFAULT 1,
                  sample_utterances VARCHAR(1000) DEFAULT '',
                  handler_bean    VARCHAR(100) NOT NULL DEFAULT '',
                  allow_group     TINYINT      NOT NULL DEFAULT 1,
                  allow_dm         TINYINT      NOT NULL DEFAULT 1,
                  sort_order      INT          NOT NULL DEFAULT 0,
                  remark          VARCHAR(500) DEFAULT '',
                  create_by       VARCHAR(50)  DEFAULT '',
                  create_time     DATETIME     DEFAULT CURRENT_TIMESTAMP,
                  update_by       VARCHAR(50)  DEFAULT '',
                  update_time     DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active       TINYINT      NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_robot_intent_code (intent_code)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='机器人意图注册'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_session (
                  id                 BIGINT       NOT NULL AUTO_INCREMENT,
                  session_key        VARCHAR(190) NOT NULL,
                  staff_id           VARCHAR(64)  NOT NULL DEFAULT '',
                  open_conversation_id VARCHAR(128) NOT NULL DEFAULT '',
                  conversation_type  VARCHAR(8)   NOT NULL DEFAULT '1',
                  state              VARCHAR(32)  NOT NULL DEFAULT 'IDLE',
                  intent_code        VARCHAR(64)  NOT NULL DEFAULT '',
                  slots_json         TEXT         NULL,
                  expire_at          DATETIME     NOT NULL,
                  create_time        DATETIME     DEFAULT CURRENT_TIMESTAMP,
                  update_time        DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active          TINYINT      NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_robot_session_key (session_key),
                  KEY idx_robot_session_expire (expire_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='机器人多轮会话'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_message_log (
                  id                 BIGINT       NOT NULL AUTO_INCREMENT,
                  direction          VARCHAR(8)   NOT NULL COMMENT 'IN/OUT',
                  staff_id           VARCHAR(64)  NOT NULL DEFAULT '',
                  open_conversation_id VARCHAR(128) NOT NULL DEFAULT '',
                  conversation_type  VARCHAR(8)   NOT NULL DEFAULT '1',
                  intent_code        VARCHAR(64)  NOT NULL DEFAULT '',
                  content            VARCHAR(2000) NOT NULL DEFAULT '',
                  success            TINYINT      NOT NULL DEFAULT 1,
                  error_msg          VARCHAR(500) DEFAULT '',
                  create_time        DATETIME     DEFAULT CURRENT_TIMESTAMP,
                  PRIMARY KEY (id),
                  KEY idx_robot_msg_time (create_time),
                  KEY idx_robot_msg_intent (intent_code)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='机器人消息流水'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS ops_link_monitor (
                  id                 BIGINT       NOT NULL AUTO_INCREMENT,
                  url                VARCHAR(1000) NOT NULL,
                  url_hash           VARCHAR(64)  NOT NULL,
                  name               VARCHAR(200) DEFAULT '',
                  remark             VARCHAR(500) DEFAULT '',
                  scope_type         VARCHAR(16)  NOT NULL DEFAULT 'GLOBAL',
                  source             VARCHAR(16)  NOT NULL DEFAULT 'robot' COMMENT 'robot/admin',
                  open_conversation_id VARCHAR(128) NOT NULL DEFAULT '',
                  conversation_type  VARCHAR(8)   NOT NULL DEFAULT '1',
                  creator_staff_id   VARCHAR(64)  NOT NULL DEFAULT '',
                  creator_user_id    BIGINT       NULL,
                  status             VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
                  interval_sec       INT          NOT NULL DEFAULT 86400,
                  timeout_ms         INT          NOT NULL DEFAULT 10000,
                  last_check_at      DATETIME     NULL,
                  last_ok            TINYINT      NULL,
                  last_status_code   INT          NULL,
                  last_error         VARCHAR(500) DEFAULT '',
                  last_alert_at      DATETIME     NULL,
                  create_by          VARCHAR(50)  DEFAULT '',
                  create_time        DATETIME     DEFAULT CURRENT_TIMESTAMP,
                  update_by          VARCHAR(50)  DEFAULT '',
                  update_time        DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active          TINYINT      NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  KEY idx_ops_lm_status (status, last_check_at),
                  KEY idx_ops_lm_hash (url_hash)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='链接监控目标'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS ops_link_monitor_check_log (
                  id           BIGINT       NOT NULL AUTO_INCREMENT,
                  monitor_id   BIGINT       NOT NULL,
                  checked_at   DATETIME     NOT NULL,
                  ok           TINYINT      NOT NULL,
                  http_status  INT          NULL,
                  latency_ms   INT          NULL,
                  error_msg    VARCHAR(500) DEFAULT '',
                  PRIMARY KEY (id),
                  KEY idx_ops_lm_check_mid (monitor_id, checked_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='链接监控探测日志'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS ops_link_monitor_alert_log (
                  id           BIGINT       NOT NULL AUTO_INCREMENT,
                  monitor_id   BIGINT       NOT NULL,
                  channel      VARCHAR(32)  NOT NULL DEFAULT 'USER' COMMENT 'USER/GROUP/ADMIN',
                  target       VARCHAR(128) NOT NULL DEFAULT '',
                  content      VARCHAR(1000) NOT NULL DEFAULT '',
                  success      TINYINT      NOT NULL DEFAULT 1,
                  error_msg    VARCHAR(500) DEFAULT '',
                  create_time  DATETIME     DEFAULT CURRENT_TIMESTAMP,
                  PRIMARY KEY (id),
                  KEY idx_ops_lm_alert_mid (monitor_id, create_time)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='链接监控告警记录'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_group_profile (
                  id                   BIGINT       NOT NULL AUTO_INCREMENT,
                  open_conversation_id VARCHAR(128) NOT NULL,
                  title                VARCHAR(200) DEFAULT '',
                  enabled              TINYINT      NOT NULL DEFAULT 1,
                  remark               VARCHAR(500) DEFAULT '',
                  session_webhook      VARCHAR(1000) DEFAULT '' COMMENT '最近一次入站 sessionWebhook，用于群内真实@',
                  session_webhook_expire_at DATETIME NULL COMMENT 'sessionWebhook 过期时间',
                  create_time          DATETIME     DEFAULT CURRENT_TIMESTAMP,
                  update_time          DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active            TINYINT      NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_robot_group_cid (open_conversation_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='机器人已见钉钉群档案'
                """);
        ensureColumn("robot_group_profile", "session_webhook", """
                ALTER TABLE robot_group_profile
                  ADD COLUMN session_webhook VARCHAR(1000) DEFAULT '' COMMENT '最近一次入站 sessionWebhook，用于群内真实@'
                  AFTER remark
                """);
        ensureColumn("robot_group_profile", "session_webhook_expire_at", """
                ALTER TABLE robot_group_profile
                  ADD COLUMN session_webhook_expire_at DATETIME NULL COMMENT 'sessionWebhook 过期时间'
                  AFTER session_webhook
                """);
        ensureColumn("robot_group_profile", "joined_at", """
                ALTER TABLE robot_group_profile
                  ADD COLUMN joined_at DATETIME NULL COMMENT '机器人首次进群/建档时间（导单窗口兜底）'
                  AFTER session_webhook_expire_at
                """);
        try {
            jdbc.update("""
                    UPDATE robot_group_profile
                       SET joined_at = create_time
                     WHERE joined_at IS NULL AND create_time IS NOT NULL
                    """);
        } catch (Exception ignored) {
            // best-effort backfill
        }
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS ops_link_monitor_probe_cookie (
                  id              TINYINT      NOT NULL DEFAULT 1,
                  cookie_header   MEDIUMTEXT   NULL COMMENT '浏览器 Cookie 头（会话），不含密码',
                  host_suffixes   VARCHAR(500) NOT NULL DEFAULT 'xiaohongshu.com,xhslink.com',
                  enabled         TINYINT      NOT NULL DEFAULT 1,
                  remark          VARCHAR(500) DEFAULT '',
                  last_cookie_alert_at DATETIME NULL COMMENT 'Cookie 失效告警最近一次（按日去重）',
                  update_by       VARCHAR(50)  DEFAULT '',
                  update_time     DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  PRIMARY KEY (id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='链接监控可选探测 Cookie'
                """);
        ensureColumn("ops_link_monitor_probe_cookie", "last_cookie_alert_at", """
                ALTER TABLE ops_link_monitor_probe_cookie
                  ADD COLUMN last_cookie_alert_at DATETIME NULL COMMENT 'Cookie 失效告警最近一次（按日去重）'
                  AFTER remark
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_import_config (
                  id                    TINYINT       NOT NULL DEFAULT 1,
                  enabled               TINYINT       NOT NULL DEFAULT 1 COMMENT '兼容旧字段',
                  group_title_keyword   VARCHAR(64)   NOT NULL DEFAULT '下单' COMMENT '兼容旧字段，规则表为准',
                  daily_collect_time    VARCHAR(8)    NOT NULL DEFAULT '16:00' COMMENT '兼容旧字段，规则表为准',
                  unify_change_enabled  TINYINT       NOT NULL DEFAULT 1 COMMENT '兼容旧字段',
                  result_hint           VARCHAR(1000) NOT NULL DEFAULT '' COMMENT '导单结果里展示的提示文案',
                  last_run_at           DATETIME      NULL,
                  last_run_msg          VARCHAR(500)  DEFAULT '',
                  update_by             VARCHAR(50)   DEFAULT '',
                  update_time           DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active             TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='小灵通导单全局配置'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_import_rule (
                  id                    BIGINT        NOT NULL AUTO_INCREMENT,
                  rule_name             VARCHAR(100)  NOT NULL DEFAULT '',
                  group_title_keyword   VARCHAR(64)   NOT NULL DEFAULT '下单' COMMENT '群名包含关键字',
                  collect_time          VARCHAR(8)    NOT NULL DEFAULT '16:00' COMMENT '每日汇总时刻 HH:mm',
                  enabled               TINYINT       NOT NULL DEFAULT 1,
                  unify_change_enabled  TINYINT       NOT NULL DEFAULT 1,
                  sort_order            INT           NOT NULL DEFAULT 0,
                  last_run_at           DATETIME      NULL,
                  last_run_msg          VARCHAR(500)  DEFAULT '',
                  last_run_day          VARCHAR(10)   DEFAULT '' COMMENT 'yyyy-MM-dd 防同日重复触发',
                  create_by             VARCHAR(50)   DEFAULT '',
                  create_time           DATETIME      DEFAULT CURRENT_TIMESTAMP,
                  update_by             VARCHAR(50)   DEFAULT '',
                  update_time           DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active             TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  KEY idx_robot_order_rule_time (enabled, collect_time, is_active)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单汇总规则（可多条）'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_inbox (
                  id                   BIGINT        NOT NULL AUTO_INCREMENT,
                  open_conversation_id VARCHAR(128)  NOT NULL,
                  staff_id             VARCHAR(64)   NOT NULL DEFAULT '',
                  content              MEDIUMTEXT    NOT NULL,
                  consumed             TINYINT       NOT NULL DEFAULT 0 COMMENT '0未汇总 1已汇总',
                  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
                  is_active            TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  KEY idx_robot_order_inbox_cid (open_conversation_id, consumed, create_time)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='群内订单文本收录（待导单汇总）'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_group_msg (
                  id                   BIGINT        NOT NULL AUTO_INCREMENT,
                  open_conversation_id VARCHAR(128)  NOT NULL,
                  msg_id               VARCHAR(128)  NOT NULL DEFAULT '',
                  staff_id             VARCHAR(64)   NOT NULL DEFAULT '',
                  sender_nick          VARCHAR(128)  NOT NULL DEFAULT '',
                  sender_type          VARCHAR(32)   NOT NULL DEFAULT 'user',
                  content              MEDIUMTEXT    NOT NULL,
                  create_at            BIGINT        NOT NULL DEFAULT 0,
                  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
                  is_active            TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_robot_order_group_msg (open_conversation_id, msg_id),
                  KEY idx_robot_order_group_msg_cid (open_conversation_id, create_time)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='机器人回调收到的群消息（钉钉 Stream /v1.0/im/bot/messages/get）'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_unmentioned (
                  id                   BIGINT        NOT NULL AUTO_INCREMENT,
                  open_conversation_id VARCHAR(128)  NOT NULL,
                  msg_id               VARCHAR(128)  NOT NULL DEFAULT '',
                  staff_id             VARCHAR(64)   NOT NULL DEFAULT '',
                  sender_nick          VARCHAR(128)  NOT NULL DEFAULT '',
                  kind                 VARCHAR(16)   NOT NULL DEFAULT 'TEXT' COMMENT 'TEXT 或 FILE',
                  file_name            VARCHAR(255)  NOT NULL DEFAULT '',
                  content              MEDIUMTEXT    NOT NULL,
                  consumed             TINYINT       NOT NULL DEFAULT 0 COMMENT '0 待纯@回收 1 已收录',
                  create_at            BIGINT        NOT NULL DEFAULT 0,
                  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
                  is_active            TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_robot_order_unmentioned (open_conversation_id, msg_id),
                  KEY idx_robot_order_unmentioned_staff (open_conversation_id, staff_id, consumed, create_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='下单群里没@机器人的消息，纯@时最多回看 2 条'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_erp_file (
                  open_conversation_id VARCHAR(128)  NOT NULL,
                  boutique_erp         LONGBLOB      NULL COMMENT '最近一次 ERP 精品门店订单导入表',
                  cold_erp             LONGBLOB      NULL COMMENT '最近一次 ERP 冷鲜顺丰导入表',
                  generated_at         DATETIME      DEFAULT CURRENT_TIMESTAMP,
                  imported             TINYINT       NOT NULL DEFAULT 0 COMMENT '0未写入企得宝 1已写入',
                  is_active            TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (open_conversation_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='本群最近一次生成的 ERP 导入表'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_group_state (
                  open_conversation_id VARCHAR(128)  NOT NULL,
                  last_success_at      DATETIME      NULL COMMENT '本日上次导单成功时间',
                  last_success_msg     VARCHAR(500)  DEFAULT '',
                  is_active            TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (open_conversation_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单群状态（汇总窗口起点）'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_trade_period (
                  id           BIGINT       NOT NULL AUTO_INCREMENT,
                  period_code  VARCHAR(8)   NOT NULL COMMENT '一天内时间段代号，如 B',
                  start_time   VARCHAR(8)   NOT NULL COMMENT '开始时刻 HH:mm',
                  end_time     VARCHAR(8)   NOT NULL COMMENT '结束时刻 HH:mm',
                  enabled      TINYINT      NOT NULL DEFAULT 1,
                  sort_order   INT          NOT NULL DEFAULT 0,
                  create_by    VARCHAR(50)  DEFAULT '',
                  create_time  DATETIME     DEFAULT CURRENT_TIMESTAMP,
                  update_by    VARCHAR(50)  DEFAULT '',
                  update_time  DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active    TINYINT      NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  KEY idx_robot_order_trade_period (enabled, is_active, sort_order)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ERP 交易单号的一天内时间段'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_trade_seq (
                  biz_date     VARCHAR(10)  NOT NULL COMMENT 'yyyy-MM-dd',
                  period_code  VARCHAR(8)   NOT NULL,
                  next_seq     INT          NOT NULL DEFAULT 1,
                  update_time  DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  PRIMARY KEY (biz_date, period_code)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='交易单号在日期+时间段内的序号'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_period_fire (
                  fire_key     VARCHAR(32)  NOT NULL COMMENT '上一段结束时刻 yyyy-MM-ddTHH:mm',
                  biz_date     VARCHAR(10)  NOT NULL DEFAULT '',
                  period_code  VARCHAR(8)   NOT NULL DEFAULT '',
                  fired_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  PRIMARY KEY (fire_key)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单 A/B 时段边界水位（补跑/防重）'
                """);
        ensureColumn("robot_order_import_rule", "result_hint", """
                ALTER TABLE robot_order_import_rule
                  ADD COLUMN result_hint VARCHAR(1000) NOT NULL DEFAULT '' COMMENT '本规则导单结果提示' AFTER unify_change_enabled
                """);
        ensureColumn("robot_order_trade_period", "rule_id", """
                ALTER TABLE robot_order_trade_period
                  ADD COLUMN rule_id BIGINT NOT NULL DEFAULT 0 COMMENT '所属下单群规则，0 表示尚未挂到规则' AFTER id
                """);
        ensureColumn("robot_order_group_state", "addon_closed_key", """
                ALTER TABLE robot_order_group_state
                  ADD COLUMN addon_closed_key VARCHAR(40) NOT NULL DEFAULT '' COMMENT '最近一次加单完毕的日期和代号，如 2026-12-18|AJD' AFTER last_success_msg
                """);
        ensureColumn("robot_order_group_state", "addon_closed_at", """
                ALTER TABLE robot_order_group_state
                  ADD COLUMN addon_closed_at DATETIME NULL COMMENT '最近一次加单完毕成功时间，下一次只出这之后的加单' AFTER addon_closed_key
                """);
        ensureColumn("robot_order_inbox", "msg_id", """
                ALTER TABLE robot_order_inbox
                  ADD COLUMN msg_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '钉钉消息 id，撤回时按它去掉收录' AFTER staff_id
                """);
        ensureColumn("robot_message_log", "msg_id", """
                ALTER TABLE robot_message_log
                  ADD COLUMN msg_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '钉钉消息 id，撤回时按它去掉流水' AFTER open_conversation_id
                """);
        ensureColumn("robot_message_log", "is_active", """
                ALTER TABLE robot_message_log
                  ADD COLUMN is_active TINYINT NOT NULL DEFAULT 1 COMMENT '0 表示这条入站消息已撤回' AFTER error_msg
                """);
        try {
            jdbc.execute("""
                    ALTER TABLE robot_order_period_fire
                      MODIFY fire_key VARCHAR(64) NOT NULL COMMENT '规则或发货单 + 上一段结束时刻'
                    """);
        } catch (Exception ex) {
            log.debug("widen period fire key skipped: {}", ex.getMessage());
        }
        createOrderAgentHubTables();
        seedOrderImportConfig();
        seedTradePeriods();
        seedRobotAgents();
        refreshOrderHintWording();
        bindOrderConfigPerRule();
    }

    /** 把全局提示和时间段复制到每条下单群规则上，之后各规则各自维护。 */
    private void bindOrderConfigPerRule() {
        try {
            jdbc.update("""
                    UPDATE robot_order_import_rule r
                      JOIN robot_order_import_config c ON c.id = 1
                       SET r.result_hint = c.result_hint
                     WHERE r.is_active = 1 AND (r.result_hint IS NULL OR r.result_hint = '')
                    """);
            jdbc.update("""
                    INSERT INTO robot_order_trade_period
                      (rule_id, period_code, start_time, end_time, enabled, sort_order, create_by, update_by, is_active)
                    SELECT r.id, p.period_code, p.start_time, p.end_time, p.enabled, p.sort_order,
                           'system', 'system', 1
                      FROM robot_order_import_rule r
                      JOIN robot_order_trade_period p
                        ON p.is_active = 1 AND p.rule_id = 0
                     WHERE r.is_active = 1
                       AND NOT EXISTS (
                           SELECT 1 FROM robot_order_trade_period x
                            WHERE x.rule_id = r.id AND x.is_active = 1
                       )
                    """);
            jdbc.update("""
                    UPDATE robot_order_trade_period
                       SET is_active = 0, update_by = 'system'
                     WHERE rule_id = 0 AND is_active = 1
                       AND EXISTS (
                           SELECT 1 FROM robot_order_trade_period x
                            WHERE x.rule_id <> 0 AND x.is_active = 1
                       )
                    """);
            jdbc.update("""
                    UPDATE robot_order_trade_period
                       SET period_code = 'B'
                     WHERE is_active = 1 AND period_code = 'A'
                       AND start_time = '14:00' AND end_time = '20:00'
                       AND create_by = 'system' AND update_by = 'system'
                    """);
            jdbc.update("""
                    UPDATE robot_order_trade_period
                       SET period_code = 'A'
                     WHERE is_active = 1 AND period_code = 'B'
                       AND start_time = '20:00' AND end_time = '14:00'
                       AND create_by = 'system' AND update_by = 'system'
                    """);
        } catch (Exception ex) {
            log.warn("bind order config per rule skipped: {}", ex.getMessage());
        }
    }

    /** 导单三机器人结构化中枢表（P0）。 */
    private void createOrderAgentHubTables() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_agent (
                  id              BIGINT       NOT NULL AUTO_INCREMENT,
                  agent_code      VARCHAR(32)  NOT NULL COMMENT 'SHIP/COLLECT/ERP',
                  agent_name      VARCHAR(64)  NOT NULL DEFAULT '',
                  client_id       VARCHAR(64)  NOT NULL DEFAULT '',
                  app_id          VARCHAR(64)  NOT NULL DEFAULT '',
                  agent_id        VARCHAR(32)  NOT NULL DEFAULT '',
                  enabled         TINYINT      NOT NULL DEFAULT 1,
                  remark          VARCHAR(500) DEFAULT '',
                  create_time     DATETIME     DEFAULT CURRENT_TIMESTAMP,
                  update_time     DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active       TINYINT      NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_robot_agent_code (agent_code),
                  KEY idx_robot_agent_client (client_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单三机器人档案'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_batch (
                  id                   BIGINT        NOT NULL AUTO_INCREMENT,
                  batch_no             VARCHAR(40)   NOT NULL,
                  agent_code           VARCHAR(32)   NOT NULL,
                  source_type          VARCHAR(32)   NOT NULL,
                  open_conversation_id VARCHAR(128)  NOT NULL DEFAULT '',
                  conversation_type    VARCHAR(8)    NOT NULL DEFAULT '1',
                  staff_id             VARCHAR(64)   NOT NULL DEFAULT '',
                  group_title          VARCHAR(200)  NOT NULL DEFAULT '',
                  biz_date             VARCHAR(10)   NOT NULL DEFAULT '',
                  period_code          VARCHAR(8)    NOT NULL DEFAULT '',
                  status               VARCHAR(24)   NOT NULL DEFAULT 'OPEN',
                  line_count           INT           NOT NULL DEFAULT 0,
                  remark               VARCHAR(500)  DEFAULT '',
                  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
                  update_time          DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active            TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_robot_order_batch_no (batch_no),
                  KEY idx_robot_order_batch_cid (open_conversation_id, biz_date, period_code),
                  KEY idx_robot_order_batch_staff (staff_id, create_time)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单批次'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_line (
                  id                   BIGINT         NOT NULL AUTO_INCREMENT,
                  batch_id             BIGINT         NOT NULL,
                  open_conversation_id VARCHAR(128)   NOT NULL DEFAULT '',
                  staff_id             VARCHAR(64)    NOT NULL DEFAULT '',
                  source_type          VARCHAR(32)    NOT NULL DEFAULT '',
                  source_msg_id        VARCHAR(128)   NOT NULL DEFAULT '',
                  line_key             VARCHAR(190)   NOT NULL DEFAULT '',
                  seq_no               INT            NOT NULL DEFAULT 1,
                  trade_no             VARCHAR(64)    NOT NULL DEFAULT '',
                  sender_name          VARCHAR(64)    NOT NULL DEFAULT '',
                  sender_mobile        VARCHAR(32)    NOT NULL DEFAULT '',
                  receiver_name        VARCHAR(64)    NOT NULL DEFAULT '',
                  receiver_mobile      VARCHAR(32)    NOT NULL DEFAULT '',
                  raw_address          VARCHAR(500)   NOT NULL DEFAULT '',
                  full_address         VARCHAR(500)   NOT NULL DEFAULT '',
                  province             VARCHAR(64)    NOT NULL DEFAULT '',
                  city                 VARCHAR(64)    NOT NULL DEFAULT '',
                  district             VARCHAR(64)    NOT NULL DEFAULT '',
                  detail_address       VARCHAR(500)   NOT NULL DEFAULT '',
                  address_status       VARCHAR(16)    NOT NULL DEFAULT '',
                  product_name         VARCHAR(200)   NOT NULL DEFAULT '',
                  goods_code           VARCHAR(64)    NOT NULL DEFAULT '',
                  goods_spec           VARCHAR(200)   NOT NULL DEFAULT '',
                  quantity             DECIMAL(12,3)  NULL,
                  unit_price           DECIMAL(12,2)  NULL,
                  amount               DECIMAL(12,2)  NULL,
                  freight              DECIMAL(12,2)  NULL,
                  remark               VARCHAR(500)   NOT NULL DEFAULT '',
                  salesperson          VARCHAR(64)    NOT NULL DEFAULT '',
                  member_name          VARCHAR(64)    NOT NULL DEFAULT '',
                  member_mobile        VARCHAR(32)    NOT NULL DEFAULT '',
                  cold_fresh           TINYINT        NOT NULL DEFAULT 0,
                  normalized_text      MEDIUMTEXT     NULL,
                  biz_date             VARCHAR(10)    NOT NULL DEFAULT '',
                  period_code          VARCHAR(8)     NOT NULL DEFAULT '',
                  status               VARCHAR(24)    NOT NULL DEFAULT 'ACTIVE',
                  create_time          DATETIME       DEFAULT CURRENT_TIMESTAMP,
                  update_time          DATETIME       DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active            TINYINT        NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_robot_order_line_key (open_conversation_id, line_key, source_msg_id),
                  KEY idx_robot_order_line_batch (batch_id),
                  KEY idx_robot_order_line_period (open_conversation_id, biz_date, period_code),
                  KEY idx_robot_order_line_mobile (receiver_mobile),
                  KEY idx_robot_order_line_staff (staff_id, create_time)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单结构化行'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_raw (
                  id                   BIGINT        NOT NULL AUTO_INCREMENT,
                  batch_id             BIGINT        NULL,
                  open_conversation_id VARCHAR(128)  NOT NULL,
                  staff_id             VARCHAR(64)   NOT NULL DEFAULT '',
                  agent_code           VARCHAR(32)   NOT NULL DEFAULT '',
                  msg_id               VARCHAR(128)  NOT NULL DEFAULT '',
                  raw_type             VARCHAR(16)   NOT NULL,
                  file_name            VARCHAR(255)  NOT NULL DEFAULT '',
                  content              MEDIUMTEXT    NULL,
                  mentioned            TINYINT       NOT NULL DEFAULT 1,
                  create_at            BIGINT        NOT NULL DEFAULT 0,
                  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
                  is_active            TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_robot_order_raw_msg (open_conversation_id, msg_id, raw_type),
                  KEY idx_robot_order_raw_cid (open_conversation_id, create_time)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单原文与附件'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_change_log (
                  id                   BIGINT        NOT NULL AUTO_INCREMENT,
                  open_conversation_id VARCHAR(128)  NOT NULL,
                  staff_id             VARCHAR(64)   NOT NULL DEFAULT '',
                  msg_id               VARCHAR(128)  NOT NULL DEFAULT '',
                  target_line_id       BIGINT        NULL,
                  change_summary       VARCHAR(1000) NOT NULL DEFAULT '',
                  before_json          MEDIUMTEXT    NULL,
                  after_json           MEDIUMTEXT    NULL,
                  raw_text             MEDIUMTEXT    NULL,
                  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
                  is_active            TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  KEY idx_robot_order_change_cid (open_conversation_id, create_time)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='下单群改单日志'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_order_artifact (
                  id                   BIGINT        NOT NULL AUTO_INCREMENT,
                  artifact_no          VARCHAR(40)   NOT NULL,
                  artifact_type        VARCHAR(32)   NOT NULL,
                  open_conversation_id VARCHAR(128)  NOT NULL DEFAULT '',
                  staff_id             VARCHAR(64)   NOT NULL DEFAULT '',
                  biz_date             VARCHAR(10)   NOT NULL DEFAULT '',
                  period_code          VARCHAR(8)    NOT NULL DEFAULT '',
                  batch_id             BIGINT        NULL,
                  file_name            VARCHAR(255)  NOT NULL DEFAULT '',
                  content_type         VARCHAR(64)   NOT NULL DEFAULT '',
                  content_blob         LONGBLOB      NULL,
                  content_json         MEDIUMTEXT    NULL,
                  push_status          VARCHAR(16)   NOT NULL DEFAULT 'NONE',
                  push_target          VARCHAR(128)  NOT NULL DEFAULT '',
                  push_error           VARCHAR(500)  DEFAULT '',
                  pushed_at            DATETIME      NULL,
                  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
                  update_time          DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  is_active            TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_robot_order_artifact_no (artifact_no),
                  KEY idx_robot_order_artifact_query (artifact_type, open_conversation_id, biz_date, period_code),
                  KEY idx_robot_order_artifact_push (push_status, period_code, biz_date)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单产物与推送状态'
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS robot_logistics_query_log (
                  id                   BIGINT        NOT NULL AUTO_INCREMENT,
                  staff_id             VARCHAR(64)   NOT NULL DEFAULT '',
                  query_mobile         VARCHAR(32)   NOT NULL DEFAULT '',
                  order_snapshot_json  MEDIUMTEXT    NULL,
                  trace_json           MEDIUMTEXT    NULL,
                  ai_intent            VARCHAR(64)   NOT NULL DEFAULT '',
                  ai_slots_json        TEXT          NULL,
                  reply_text           MEDIUMTEXT    NULL,
                  success              TINYINT       NOT NULL DEFAULT 1,
                  error_msg            VARCHAR(500)  DEFAULT '',
                  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
                  is_active            TINYINT       NOT NULL DEFAULT 1,
                  PRIMARY KEY (id),
                  KEY idx_robot_logistics_mobile (query_mobile, create_time),
                  KEY idx_robot_logistics_intent (ai_intent, create_time)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ERP助手物流查单与话术'
                """);
    }

    private void seedRobotAgents() {
        upsertRobotAgent("SHIP", "发货单机器人", "dingnx93bzawd1ufgfkk",
                "7dc0a2df-b52c-45dd-ba5e-3320dcbe547a", "5196023142");
        upsertRobotAgent("COLLECT", "小灵通机器人", "",
                "fdc0e322-33fb-4f09-a9a0-ce9584dfa867", "5015079146");
        upsertRobotAgent("ERP", "ERP订单助手", "dingka8wptf8pbhlahxu",
                "963652e1-e2ea-46a5-a655-754c304711aa", "5199468591");
    }

    private void upsertRobotAgent(String code, String name, String clientId, String appId, String agentId) {
        jdbc.update("""
                INSERT INTO robot_agent
                  (agent_code, agent_name, client_id, app_id, agent_id, enabled, create_time, is_active)
                VALUES (?, ?, ?, ?, ?, 1, NOW(), 1)
                ON DUPLICATE KEY UPDATE
                  agent_name = VALUES(agent_name),
                  client_id = IF(VALUES(client_id) <> '', VALUES(client_id), client_id),
                  app_id = VALUES(app_id),
                  agent_id = VALUES(agent_id),
                  enabled = 1,
                  is_active = 1
                """, code, name, clientId, appId, agentId);
    }

    private void seedTradePeriods() {
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList("""
                    SELECT period_code, start_time, end_time, create_by, update_by
                      FROM robot_order_trade_period
                     WHERE is_active = 1
                     ORDER BY sort_order ASC, id ASC
                    """);
        } catch (Exception ex) {
            log.debug("load trade periods for seed skipped: {}", ex.getMessage());
            return;
        }
        if (rows.isEmpty()) {
            insertDefaultTradePeriods();
            return;
        }
        if (isMistakenThreePeriodDefault(rows) || isPreviousTwoPeriodDefault(rows)) {
            jdbc.update("""
                    UPDATE robot_order_trade_period
                       SET is_active = 0, update_by = 'system'
                     WHERE is_active = 1 AND create_by = 'system'
                    """);
            insertDefaultTradePeriods();
        }
    }

    private void insertDefaultTradePeriods() {
        jdbc.update("""
                INSERT INTO robot_order_trade_period
                  (period_code, start_time, end_time, enabled, sort_order, create_by, update_by, is_active)
                VALUES
                  ('B', '14:00', '20:00', 1, 10, 'system', 'system', 1),
                  ('A', '20:00', '14:00', 1, 20, 'system', 'system', 1)
                """);
    }

    private static boolean isMistakenThreePeriodDefault(List<Map<String, Object>> rows) {
        if (rows.size() != 3) {
            return false;
        }
        return samePeriod(rows.get(0), "A", "00:00", "12:00")
                && samePeriod(rows.get(1), "B", "12:00", "18:00")
                && samePeriod(rows.get(2), "C", "18:00", "23:59");
    }

    private static boolean isPreviousTwoPeriodDefault(List<Map<String, Object>> rows) {
        if (rows.size() != 2) {
            return false;
        }
        boolean oldTwelveSplit = samePeriod(rows.get(0), "A", "00:00", "12:00")
                && samePeriod(rows.get(1), "B", "12:00", "23:59");
        boolean oldFourteenSplit = samePeriod(rows.get(0), "A", "00:00", "14:00")
                && samePeriod(rows.get(1), "B", "14:00", "23:59");
        return oldTwelveSplit || oldFourteenSplit;
    }

    private static boolean samePeriod(Map<String, Object> row, String code, String start, String end) {
        return code.equals(String.valueOf(row.get("period_code")))
                && start.equals(String.valueOf(row.get("start_time")))
                && end.equals(String.valueOf(row.get("end_time")))
                && "system".equals(String.valueOf(row.get("create_by")))
                && "system".equals(String.valueOf(row.get("update_by")));
    }

    private void refreshOrderHintWording() {
        try {
            jdbc.update("""
                    UPDATE robot_order_import_config
                       SET result_hint = REPLACE(result_hint, '群内粘贴订单无需 @', '群内粘贴订单请 @机器人')
                     WHERE id = 1 AND result_hint LIKE '%群内粘贴订单无需 @%'
                    """);
            jdbc.update("""
                    UPDATE robot_order_import_config
                       SET result_hint = REPLACE(result_hint, '核对后 @「导入ERP」',
                           '请下载 ERP 导入表格后，在企得宝中手工导入')
                     WHERE id = 1 AND result_hint LIKE '%核对后 @「导入ERP」%'
                    """);
            jdbc.update("""
                    UPDATE robot_order_import_config
                       SET result_hint = REPLACE(result_hint,
                           '核对发货单后 @「已核对发货单」，按 ERP 精品表和冷鲜顺丰表写入企得宝',
                           '请下载 ERP 导入表格后，在企得宝中手工导入')
                     WHERE result_hint LIKE '%已核对发货单%'
                    """);
            jdbc.update("""
                    UPDATE robot_order_import_config
                       SET result_hint = ?
                     WHERE id = 1 AND (
                           result_hint LIKE '%生成发货单%'
                        OR result_hint LIKE '%写入企得宝%'
                        OR result_hint LIKE '%上次生成成功%'
                        OR result_hint LIKE '%生成导入文件%'
                        OR result_hint LIKE '%每天 16:00%'
                        OR result_hint LIKE '%请在 ERP 助手单聊%'
                        OR result_hint = ''
                     )
                    """, OrderImportConfigDefaults.RESULT_HINT);
        } catch (Exception ex) {
            log.debug("refresh order hint wording skipped: {}", ex.getMessage());
        }
    }

    private void seedOrderImportConfig() {
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(1) FROM robot_order_import_config WHERE id = 1", Integer.class);
        if (cnt == null || cnt == 0) {
            jdbc.update("""
                    INSERT INTO robot_order_import_config
                      (id, enabled, group_title_keyword, daily_collect_time, unify_change_enabled, result_hint, update_by, is_active)
                    VALUES (1, 1, '下单', '20:00', 1, ?, 'system', 1)
                    """, OrderImportConfigDefaults.RESULT_HINT);
        }
        Integer ruleCnt = jdbc.queryForObject(
                "SELECT COUNT(1) FROM robot_order_import_rule WHERE is_active = 1", Integer.class);
        if (ruleCnt != null && ruleCnt > 0) {
            return;
        }
        String keyword = OrderImportConfigDefaults.GROUP_KEYWORD;
        String time = OrderImportConfigDefaults.DAILY_COLLECT_TIME;
        int enabled = 1;
        int unify = 1;
        try {
            var row = jdbc.queryForMap("""
                    SELECT group_title_keyword, daily_collect_time, enabled, unify_change_enabled
                      FROM robot_order_import_config WHERE id = 1
                    """);
            if (row.get("group_title_keyword") != null
                    && String.valueOf(row.get("group_title_keyword")).trim().length() > 0) {
                keyword = String.valueOf(row.get("group_title_keyword")).trim();
            }
            if (row.get("daily_collect_time") != null
                    && String.valueOf(row.get("daily_collect_time")).trim().matches("^([01]\\d|2[0-3]):[0-5]\\d$")) {
                time = String.valueOf(row.get("daily_collect_time")).trim();
            }
            if (row.get("enabled") instanceof Number n) {
                enabled = n.intValue() == 1 ? 1 : 0;
            }
            if (row.get("unify_change_enabled") instanceof Number n) {
                unify = n.intValue() == 1 ? 1 : 0;
            }
        } catch (Exception ignored) {
            // keep defaults
        }
        jdbc.update("""
                INSERT INTO robot_order_import_rule
                  (rule_name, group_title_keyword, collect_time, enabled, unify_change_enabled,
                   sort_order, create_by, update_by, is_active)
                VALUES (?, ?, ?, ?, ?, 10, 'system', 'system', 1)
                """, OrderImportConfigDefaults.DEFAULT_RULE_NAME, keyword, time, enabled, unify);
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

    private void seedIntents() {
        upsertIntent("calendar.freebusy", "查闲忙/约面试开会", 1, "查 Bella 有没有空;安排面试;约开会", "calendarFreeBusyHandler", 1, 1, 10);
        upsertIntent("link_monitor.add", "添加链接监控", 1, "帮我监控一个链接;要监控这个网址", "linkMonitorHandler", 1, 1, 20);
        upsertIntent("link_monitor.list", "查询监控链接", 1, "现在我有几个在监控的链接;看看正在监控的网址", "linkMonitorHandler", 1, 1, 25);
        upsertIntent("link_monitor.abnormal", "查询异常监控", 1,
                "目前监控的笔记是否有异常;监控的链接哪些有异常;监控有没有问题",
                "linkMonitorHandler", 1, 1, 26);
        upsertIntent("link_monitor.delete", "删除链接监控", 1, "删掉监控链接;取消监控", "linkMonitorHandler", 1, 1, 30);
        upsertIntent("order.import", "生成发货单", 1, "生成发货单;发货单;导单", "orderImportHandler", 0, 1, 15);
        upsertIntent("order.ship.ingest", "发货单收录", 1, "发件人：;收件人", "orderImportHandler", 0, 1, 14);
        upsertIntent("order.ship.export", "生成发货单", 1, "生成发货单", "orderImportHandler", 0, 1, 15);
        upsertIntent("order.collect.ingest", "下单群收集", 1, "@小灵通 订单", "orderImportHandler", 1, 0, 17);
        upsertIntent("order.collect.change", "下单群改单", 1, "把地址改成", "orderImportHandler", 1, 0, 18);
        upsertIntent("order.erp.download", "下载ERP", 1, "下载ERP;导出导入表", "orderErpAssistHandler", 1, 1, 19);
        upsertIntent("order.erp.snapshot", "审单", 1, "审单;订单快照", "orderErpAssistHandler", 1, 1, 20);
        upsertIntent("order.erp.product_snapshot", "报单", 1, "报单;产品汇总;时段报单", "orderErpAssistHandler", 1, 1, 21);
        upsertIntent("order.erp.trace", "查物流轨迹", 1, "查物流;物流轨迹", "orderErpAssistHandler", 0, 1, 22);
        upsertIntent("order.erp.trace_reply", "物流话术", 1, "帮我回客户;物流话术", "orderErpAssistHandler", 0, 1, 23);
        upsertIntent("robot.help", "帮助/菜单", 1, "你能做什么;帮助;菜单", "helpHandler", 1, 1, 1);
        jdbc.update("""
                UPDATE robot_intent
                   SET enabled = 0, allow_group = 0, allow_dm = 0, is_active = 0, update_by = 'system'
                 WHERE intent_code = 'order.erp_import'
                """);
    }

    private void upsertIntent(String code, String name, int enabled, String samples, String handler,
                              int allowGroup, int allowDm, int sort) {
        jdbc.update("""
                INSERT INTO robot_intent (intent_code, intent_name, enabled, sample_utterances, handler_bean,
                  allow_group, allow_dm, sort_order, create_by, is_active)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'system', 1)
                ON DUPLICATE KEY UPDATE
                  intent_name = VALUES(intent_name),
                  sample_utterances = VALUES(sample_utterances),
                  handler_bean = VALUES(handler_bean),
                  allow_group = VALUES(allow_group),
                  allow_dm = VALUES(allow_dm),
                  sort_order = VALUES(sort_order),
                  is_active = 1
                """, code, name, enabled, samples, handler, allowGroup, allowDm, sort);
    }

    private void ensureMenus() {
        SysMenuSeedSupport.assertIdsInRange(SysMenuIdRanges.Owner.ROBOT,
                250, 251, 252, 253, 254, 255, 256, 257, 258, 259, 260, 290, 291, 292, 293, 294, 295, 350, 351);
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 250, "机器人", 0, 45, "/robot", "", "M",
                "", "RobotOutlined", "多意图机器人后台");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 251, "意图管理", 250, 1, "intent",
                "robot/intent/index", "C", "robot:intent:list", "ApartmentOutlined", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 252, "意图编辑", 251, 1, "", "", "F",
                "robot:intent:edit", "#", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 253, "会话列表", 250, 2, "session",
                "robot/session/index", "C", "robot:session:list", "MessageOutlined", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 254, "结束会话", 253, 1, "", "", "F",
                "robot:session:end", "#", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 255, "消息流水", 250, 3, "message",
                "robot/message/index", "C", "robot:message:list", "UnorderedListOutlined", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 256, "链接监控", 250, 4, "link-monitor",
                "robot/link-monitor/index", "C", "robot:link-monitor:list", "LinkOutlined", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 257, "监控新增", 256, 1, "", "", "F",
                "robot:link-monitor:add", "#", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 258, "监控编辑", 256, 2, "", "", "F",
                "robot:link-monitor:edit", "#", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 259, "监控删除", 256, 3, "", "", "F",
                "robot:link-monitor:delete", "#", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 260, "立即探测", 256, 4, "", "", "F",
                "robot:link-monitor:probe", "#", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 290, "导单配置", 250, 5, "order-config",
                "robot/order-config/index", "C", "robot:order-config:list", "FileExcelOutlined",
                "下单群每日统一变更与结果提示");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 291, "导单配置保存", 290, 1, "", "", "F",
                "robot:order-config:edit", "#", "");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 292, "清除测试数据", 290, 2, "", "", "F",
                "robot:order-config:purge", "#", "清除王方扬与三个导单机器人的测试对话");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 293, "按订单号查企得宝订单", 290, 3, "", "", "F",
                "robot:order-config:probe", "#", "与 ERP 订单助手同一条查单链路");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 294, "收集信息", 250, 6, "order-collected",
                "robot/order-collected/index", "C", "robot:collect:list", "ProfileOutlined",
                "发货单、小灵通、ERP订单助手收集到的订单");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 295, "删除空收集", 294, 1, "", "", "F",
                "robot:collect:purge", "#", "删除没有收件人、商品和地址的收集记录");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 350, "手动收录", 294, 2, "", "", "F",
                "robot:collect:add", "#", "把漏掉的订单原文按群内 @ 收录到指定群");
        SysMenuSeedSupport.upsert(jdbc, SysMenuIdRanges.Owner.ROBOT, 351, "改正收集", 294, 3, "", "", "F",
                "robot:collect:edit", "#", "改正识别错的收货人、地址、商品和数量");
        jdbc.update("""
                INSERT IGNORE INTO sys_role_menu (role_id, menu_id, is_active)
                SELECT 1, menu_id, 1 FROM sys_menu
                WHERE menu_id BETWEEN 250 AND 260 OR menu_id IN (290, 291, 292, 293, 294, 295, 350, 351)
                """);
        jdbc.update("""
                INSERT IGNORE INTO sys_role_menu (role_id, menu_id, is_active)
                SELECT role_id, 292, 1 FROM sys_role_menu
                WHERE menu_id = 291 AND is_active = 1
                """);
        jdbc.update("""
                INSERT IGNORE INTO sys_role_menu (role_id, menu_id, is_active)
                SELECT role_id, 293, 1 FROM sys_role_menu
                WHERE menu_id = 291 AND is_active = 1
                """);
        jdbc.update("""
                INSERT IGNORE INTO sys_role_menu (role_id, menu_id, is_active)
                SELECT role_id, 294, 1 FROM sys_role_menu
                WHERE menu_id = 290 AND is_active = 1
                """);
        jdbc.update("""
                INSERT IGNORE INTO sys_role_menu (role_id, menu_id, is_active)
                SELECT role_id, 295, 1 FROM sys_role_menu
                WHERE menu_id = 294 AND is_active = 1
                """);
        jdbc.update("""
                INSERT IGNORE INTO sys_role_menu (role_id, menu_id, is_active)
                SELECT role_id, 350, 1 FROM sys_role_menu
                WHERE menu_id = 294 AND is_active = 1
                """);
        jdbc.update("""
                INSERT IGNORE INTO sys_role_menu (role_id, menu_id, is_active)
                SELECT role_id, 351, 1 FROM sys_role_menu
                WHERE menu_id = 294 AND is_active = 1
                """);
    }
}
