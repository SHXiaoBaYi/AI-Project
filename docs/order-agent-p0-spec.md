# 导单三机器人 P0 规格（DDL / 意图 / 调度）

> 状态：**P0 主链路已开始落地**（Schema / 三机器人 Stream / 静默收集 / 时段调度 / ERP 助手最小集 / 关闭自动导入）。  
> 导单配置页已按 A/B + C10（按需自取）对齐；群导出窗口统一「上一段 A/B」。  
> 已修：发文件失败可重试（不假 SENT）、SHIP/ERP 单聊发文件身份、时段水位补跑、发货单调度排除下单群、一天汇总不被 A 半成品挡住。  
> 快照 UI 样式仍待补；钉钉 Client Secret 仅环境变量（不入库）。

## 0. 已拍板约束

| ID | 结论 |
|----|------|
| C1 | 下单群仅 A/B 两时段回复「统计好的 ERP 导入文件」；平时 @ 收集零回复 |
| C3 | 关闭自动导入企得宝（禁用 `order.erp_import` 写单；保留人工下载导入） |
| C4 | 改单仅下单群 @小灵通 |
| C5 | 发货单机器人两时段自动产出；推给对应单聊员工 |
| C7 | 必须 @ 才收集（导单相关关闭未 @ 拉群入库） |
| C8 | ERP 导入表时段产物**只推回下单群**；不另推指定人 |
| C9 | 产品维汇总 Excel/竖屏 PNG **仅 ERP 助手单聊下发**；下单群不推 |
| C10 | 汇总**不自动私聊**：产品汇总/订单快照/一天汇总由 ERP 助手单聊「一天汇总 / 时段汇总 / 订单快照」按需自取 |
| — | 小灵通继续兼闲忙 / 链接监控 |
| 时段 | A=`14:00–20:00`；B=`20:00–次日14:00`；群/单聊出表窗口统一=**上一段 A/B** |
| ERP 列 | 支付时间、支付金额留空 |

机器人档案（profile）：

| profile | 钉钉应用 | 场景 |
|---------|----------|------|
| `SHIP` | 发货单机器人 | 仅单聊 |
| `COLLECT` | 小灵通（主应用） | 下单群导单收集 + 时段推 ERP；单聊闲忙/链接 |
| `ERP` | ERP订单助手 | 仅单聊 |

凭证：`clientId` 可落库映射；`clientSecret` 仅环境变量（`DINGTALK_*` / `DINGTALK_SHIP_*` / `DINGTALK_ERP_*`）。

---

## 1. 落库 DDL

### 1.1 新增表

```sql
-- 三机器人档案（secret 不入库）
CREATE TABLE IF NOT EXISTS robot_agent (
  id              BIGINT       NOT NULL AUTO_INCREMENT,
  agent_code      VARCHAR(32)  NOT NULL COMMENT 'SHIP/COLLECT/ERP',
  agent_name      VARCHAR(64)  NOT NULL DEFAULT '',
  client_id       VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '钉钉 ClientId=robotCode',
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单三机器人档案';

-- 一次收集/解析/汇总批次
CREATE TABLE IF NOT EXISTS robot_order_batch (
  id                   BIGINT        NOT NULL AUTO_INCREMENT,
  batch_no             VARCHAR(40)   NOT NULL COMMENT '业务批次号',
  agent_code           VARCHAR(32)   NOT NULL COMMENT 'SHIP/COLLECT/ERP',
  source_type          VARCHAR(32)   NOT NULL COMMENT 'ship_dm/group_text/group_file/group_change/period_job',
  open_conversation_id VARCHAR(128)  NOT NULL DEFAULT '',
  conversation_type    VARCHAR(8)    NOT NULL DEFAULT '1',
  staff_id             VARCHAR(64)   NOT NULL DEFAULT '' COMMENT '贡献/归属员工',
  group_title          VARCHAR(200)  NOT NULL DEFAULT '',
  biz_date             VARCHAR(10)   NOT NULL DEFAULT '' COMMENT 'yyyy-MM-dd 业务日',
  period_code          VARCHAR(8)    NOT NULL DEFAULT '' COMMENT 'A/B，可空',
  status               VARCHAR(24)   NOT NULL DEFAULT 'OPEN'
                       COMMENT 'OPEN/READY/EXPORTED/PUSHED/CANCELLED',
  line_count           INT           NOT NULL DEFAULT 0,
  remark               VARCHAR(500)  DEFAULT '',
  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
  update_time          DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_active            TINYINT       NOT NULL DEFAULT 1,
  PRIMARY KEY (id),
  UNIQUE KEY uk_robot_order_batch_no (batch_no),
  KEY idx_robot_order_batch_cid (open_conversation_id, biz_date, period_code),
  KEY idx_robot_order_batch_staff (staff_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单批次';

-- 结构化订单行（三机器人共享中枢）
CREATE TABLE IF NOT EXISTS robot_order_line (
  id                   BIGINT         NOT NULL AUTO_INCREMENT,
  batch_id             BIGINT         NOT NULL,
  open_conversation_id VARCHAR(128)   NOT NULL DEFAULT '',
  staff_id             VARCHAR(64)    NOT NULL DEFAULT '',
  source_type          VARCHAR(32)    NOT NULL DEFAULT '',
  source_msg_id        VARCHAR(128)   NOT NULL DEFAULT '',
  line_key             VARCHAR(190)   NOT NULL DEFAULT '' COMMENT '去重键',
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
  address_status       VARCHAR(16)    NOT NULL DEFAULT '' COMMENT 'OK/FIXED/BLOCK',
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
  normalized_text      MEDIUMTEXT     NULL COMMENT '标准订单文字快照',
  biz_date             VARCHAR(10)    NOT NULL DEFAULT '',
  period_code          VARCHAR(8)     NOT NULL DEFAULT '',
  status               VARCHAR(24)    NOT NULL DEFAULT 'ACTIVE'
                       COMMENT 'ACTIVE/CHANGED/CANCELLED/EXPORTED',
  create_time          DATETIME       DEFAULT CURRENT_TIMESTAMP,
  update_time          DATETIME       DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  is_active            TINYINT        NOT NULL DEFAULT 1,
  PRIMARY KEY (id),
  UNIQUE KEY uk_robot_order_line_key (open_conversation_id, line_key, source_msg_id),
  KEY idx_robot_order_line_batch (batch_id),
  KEY idx_robot_order_line_period (open_conversation_id, biz_date, period_code),
  KEY idx_robot_order_line_mobile (receiver_mobile),
  KEY idx_robot_order_line_staff (staff_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单结构化行';

-- 原文/文件/OCR（可演进自 inbox，P0 新建并行，旧表只读兼容）
CREATE TABLE IF NOT EXISTS robot_order_raw (
  id                   BIGINT        NOT NULL AUTO_INCREMENT,
  batch_id             BIGINT        NULL,
  open_conversation_id VARCHAR(128)  NOT NULL,
  staff_id             VARCHAR(64)   NOT NULL DEFAULT '',
  agent_code           VARCHAR(32)   NOT NULL DEFAULT '',
  msg_id               VARCHAR(128)  NOT NULL DEFAULT '',
  raw_type             VARCHAR(16)   NOT NULL COMMENT 'TEXT/FILE/IMAGE',
  file_name            VARCHAR(255)  NOT NULL DEFAULT '',
  content              MEDIUMTEXT    NULL,
  mentioned            TINYINT       NOT NULL DEFAULT 1 COMMENT '导单收集必须为1',
  create_at            BIGINT        NOT NULL DEFAULT 0,
  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
  is_active            TINYINT       NOT NULL DEFAULT 1,
  PRIMARY KEY (id),
  UNIQUE KEY uk_robot_order_raw_msg (open_conversation_id, msg_id, raw_type),
  KEY idx_robot_order_raw_cid (open_conversation_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单原文与附件';

-- 改单审计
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='下单群改单日志';

-- 产物：发货单 / ERP xls / 快照 JSON
CREATE TABLE IF NOT EXISTS robot_order_artifact (
  id                   BIGINT        NOT NULL AUTO_INCREMENT,
  artifact_no          VARCHAR(40)   NOT NULL,
  artifact_type        VARCHAR(32)   NOT NULL
                       COMMENT 'SHIP_SHEET/ERP_BOUTIQUE/ERP_COLD/ORDER_SNAPSHOT/PRODUCT_SNAPSHOT',
  open_conversation_id VARCHAR(128)  NOT NULL DEFAULT '',
  staff_id             VARCHAR(64)   NOT NULL DEFAULT '' COMMENT '推送对象，SHIP 时段用',
  biz_date             VARCHAR(10)   NOT NULL DEFAULT '',
  period_code          VARCHAR(8)    NOT NULL DEFAULT '',
  batch_id             BIGINT        NULL,
  file_name            VARCHAR(255)  NOT NULL DEFAULT '',
  content_type         VARCHAR(64)   NOT NULL DEFAULT '',
  content_blob         LONGBLOB      NULL,
  content_json         MEDIUMTEXT    NULL,
  push_status          VARCHAR(16)   NOT NULL DEFAULT 'NONE'
                       COMMENT 'NONE/PENDING/SENT/FAILED',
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导单产物与推送状态';

-- 物流+AI 话术审计
CREATE TABLE IF NOT EXISTS robot_logistics_query_log (
  id                   BIGINT        NOT NULL AUTO_INCREMENT,
  staff_id             VARCHAR(64)   NOT NULL DEFAULT '',
  query_mobile         VARCHAR(32)   NOT NULL DEFAULT '',
  order_snapshot_json  MEDIUMTEXT    NULL,
  trace_json           MEDIUMTEXT    NULL,
  ai_intent            VARCHAR(64)   NOT NULL DEFAULT ''
                       COMMENT 'UNATTENDED_DROP/PROXY_SIGN/NEED_ASSIST/REJECT_UNKNOWN_SENDER/UNKNOWN',
  ai_slots_json        TEXT          NULL,
  reply_text           MEDIUMTEXT    NULL,
  success              TINYINT       NOT NULL DEFAULT 1,
  error_msg            VARCHAR(500)  DEFAULT '',
  create_time          DATETIME      DEFAULT CURRENT_TIMESTAMP,
  is_active            TINYINT       NOT NULL DEFAULT 1,
  PRIMARY KEY (id),
  KEY idx_robot_logistics_mobile (query_mobile, create_time),
  KEY idx_robot_logistics_intent (ai_intent, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='ERP助手物流查单与话术';
```

### 1.2 现有表处理策略

| 现表 | P0 策略 |
|------|---------|
| `robot_order_inbox` | 保留只读兼容；新写入走 `robot_order_raw` + `robot_order_line` |
| `robot_order_group_msg` | 可继续记回调原文；导单业务以 `robot_order_raw` 为准且 `mentioned=1` |
| `robot_order_erp_file` | 迁移为写 `robot_order_artifact`（按群+时段多版本）；旧表可双写一阶段后废弃 |
| `robot_order_trade_period` / `trade_seq` | **继续使用**（A/B 已改） |
| `robot_order_import_rule` | 群名关键字仍可用于「哪些群跑时段 ERP 推送」；`collect_time` 改为对齐 A/B 边界或改为引用 period 表 |
| `order.erp_import` 意图 | `enabled=0`，Handler 直接返回已关闭 |

种子 `robot_agent`（示例，secret 不写库）：

| agent_code | client_id（与配置一致） |
|------------|-------------------------|
| SHIP | `dingnx93bzawd1ufgfkk` |
| COLLECT | 主应用 ClientId |
| ERP | `dingka8wptf8pbhlahxu` |

---

## 2. 意图清单

### 2.1 按 profile 白名单

| intent_code | 名称 | SHIP | COLLECT 群 | COLLECT 单聊 | ERP | 说明 |
|-------------|------|:----:|:----------:|:------------:|:---:|------|
| `order.ship.ingest` | 收录订单 | ✓ | | | | 文字/图/文件；可多单 |
| `order.ship.export` | 生成发货单 | ✓ | | | | 手动触发出 Sheet3+标准文字 |
| `order.collect.ingest` | 群收集 | | ✓（须@） | | | **不回复** |
| `order.collect.change` | 群改单 | | ✓（须@） | | | 落 change_log；**不回复** |
| `order.erp.download` | 下载 ERP 表 | | | | ✓ | 选群/时段 |
| `order.erp.snapshot` | 订单快照 | | | | ✓ | 时段自动落库；仅 ERP 单聊下发 Excel+竖屏图；同收货人合并 |
| `order.erp.product_snapshot` | 产品汇总 | | | | ✓ | 默认**业务日一天汇总**（D 14:00～次日14:00=A下午+B上午）；「时段汇总」出 A/B |
| `order.erp.trace` | 查物流 | | | | ✓ | 手机号 |
| `order.erp.trace_reply` | 物流+话术 | | | | ✓ | AI 意图→4 场景 |
| `calendar.freebusy` | 闲忙 | | 可选 | ✓ | | 现有 |
| `link_monitor.*` | 链接监控 | | 可选 | ✓ | | 现有 |
| `order.import` | 旧生成导入 | | 废弃交互 | | | 群手动出表下线，改调度 |
| `order.erp_import` | 旧写企得宝 | | | | | **enabled=0** |
| `robot.help` | 帮助 | ✓ | 群不答导单帮助 | ✓ | ✓ | 群导单零回复 |

### 2.2 Ingress 规则（实现要点）

1. `robotCode → agent_code`；无匹配则走主应用 COLLECT。  
2. **COLLECT + 群 + 未 @**：直接 return（不 collect、不 reply）。  
3. **COLLECT + 群 + 已 @ + 导单/改单**：写 raw/line/change 后 **return 且不调用 replyRobot**。  
4. **COLLECT + 群 + 闲忙/链接**：保持现网（可回复）。  
5. **SHIP**：拒绝群；只处理 ship 意图。  
6. **ERP**：拒绝群；只处理 erp 意图。  
7. 关闭 dws「未 @ 订单入库」对导单路径的写入（C7）。

### 2.3 AI 话术意图枚举（非关键词路由）

模型输入：客服粘贴话术解析（订单号/门店/收件人/电话/@跟单客服/放置点/现场提示）+ 企得宝订单事实 + 物流轨迹。  
模型输出 JSON：

```json
{
  "intent": "UNATTENDED_DROP | PROXY_SIGN | NEED_ASSIST | REJECT_UNKNOWN_SENDER | UNKNOWN",
  "slots": { "orderNo":"", "receiverName":"", "mobile":"", "shop":"", "goods":"", "place":"", "staff":"" },
  "reply": "最终对客话术（尽量带回订单信息）"
}
```

| intent | 场景 |
|--------|------|
| `UNATTENDED_DROP` | 电话无人接听，放门口/门卫/驿站 |
| `PROXY_SIGN` | 家人/前台/同事/朋友代签 |
| `NEED_ASSIST` | 联系不上客户，需购买人协助（联系取件/冷冻储存等） |
| `REJECT_UNKNOWN_SENDER` | 收货人因不清楚发件人拒收 |
| `UNKNOWN` | 不硬套模板，返回事实摘要 |

禁止用字面规则匹配场景；缺槽位省略，不编造。ERP 助手可直接粘贴 `SO… 门店 收件人 手机 …@客服 电话无人接听…` 多单话术。

---

## 3. 调度触发点

统一时区：`Asia/Shanghai`。时段定义读 `robot_order_trade_period`。

| Job | Cron 建议 | 触发逻辑 | 产物 / 推送 |
|-----|-----------|----------|-------------|
| `ShipPeriodExportJob` | 每分钟扫；在 **14:00、20:00** 各触发一次（边界=上一段结束） | 汇总上一段 `source_type=ship_dm` 且未 EXPORTED 的 line，**按 staff_id 分组** | `SHIP_SHEET`（+可选标准文字）；`push_target=staff_id` 单聊推送 |
| `GroupErpPeriodExportJob` | 同上两个边界 | 对 `import_rule` 命中的下单群，汇总上一段 **须 @ 收集** 的 ACTIVE line | 群内仅 `ERP_BOUTIQUE` + `ERP_COLD`；**产品汇总只落库**，由 ERP 助手单聊取用（不下发群） |

边界语义与现 `OrderShipPeriod.previous` 对齐：到点跑 **上一个** period。

幂等：`(artifact_type, open_conversation_id|staff_id, biz_date, period_code)` 已存在且 `push_status=SENT` 则跳过。

---

## 4. P0 实现顺序（编码阶段）

1. **SchemaMigrator**：建新表 + 种子 `robot_agent`；禁用 `order.erp_import`。  
2. **配置 / Stream**：`erp-robot` 凭证与第三条 Stream；Ingress 按 profile 分流。  
3. **Collect 静默**：群 @ 只落库不回复；强制 mentioned。  
4. **结构化写入**：SHIP/COLLECT 解析结果写 `batch/line/raw`。  
5. **ShipPeriodExportJob**：按时段推给单聊员工。  
6. **GroupErpPeriodExportJob**：按时段回群推 ERP 文件；支付列留空。  
7. **关闭自动导入**：Handler/路由双保险。  
8. **ERP 助手最小集**：下载 ERP（读 artifact/现场生成）；查物流；`trace_reply` AI 四场景。  
9. 产品维汇总 + 订单快照：时段落库 Excel/竖屏 PNG；**仅 ERP 助手单聊下发**；订单快照同收货人合并货品。

---

## 5. 验收清单（P0）

- [ ] 发货单单聊下单 → 库中有 raw+line；时段到点该员工收到发货单  
- [ ] 下单群未 @ → 库无新增导单数据、群无机器人消息  
- [ ] 下单群 @ 订单/改单 → 有落库、群无即时回复  
- [ ] A/B 到点 → 群仅推送 ERP 文件；产品汇总不出现在群里  
- [ ] ERP 助手「一天汇总」→ 业务日 D（14:00～次日14:00）A+B 合计；「时段汇总」→ A=下午 / B=上午  
- [ ] 产品汇总列：系统单 / A4 / 小票；固定 SKU 色带；南疆标红；总件数正确  
- [ ] ERP 助手「订单快照」→ Excel+竖屏图；同收货人合并货品*数量；手机/地址简写  
- [ ] 「已核对发货单」/导入意图 → 明确提示已关闭  
- [ ] ERP 助手可按群+时段下载与群推一致的表；支付时间/金额为空  
- [ ] 物流+话术：AI 返回四类之一或 UNKNOWN，审计表有记录  
- [ ] 小灵通单聊闲忙/链接监控仍可用  

---

## 6. 仍后置（不阻塞 P0 主链路）

- 旧 `inbox` / `erp_file` 数据迁移脚本（可双写过渡）
