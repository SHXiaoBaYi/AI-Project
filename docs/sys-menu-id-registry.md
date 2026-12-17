# sys_menu.menu_id 号段登记

> **硬性约定**：新增功能菜单前，必须先查本表选空闲 ID，写入代码的同时**更新本表**与 `SysMenuIdRanges.java`。  
> 禁止凭感觉「接下一个整数」；禁止跨模块占用；禁止用 `ON DUPLICATE KEY UPDATE` 覆盖他模块已有菜单。

运行时守卫：`SysMenuSeedSupport.upsert`（号段校验 + 拒绝跨模块覆盖）+ 启动审计 `SysMenuIdAuditRunner`。

## 号段总表

| 号段 | 模块 | 维护入口 |
|------|------|----------|
| 1–99 | 系统核心（用户/角色/菜单等） | 初始化 SQL / 系统管理 |
| 100–139、150–159、170–199、310–319 | GEO | `GeoSchemaMigrator` |
| **355–369** | **GEO 自动监测**（GEO 子段） | `GeoSchemaMigrator` |
| 140–149、280–289 | 系统扩展（AI / 钉钉 / 日程规则 / 乐享） | `AiSchemaMigrator` / `DingTalkSchemaMigrator` / `LexiangSchemaMigrator` |
| 160–169 | 数据看板 | `db/v13_board_menu.sql` 等 |
| **200–249、261–279** | **招聘 HR** | `HrSchemaMigrator` |
| **250–260、290–295、350–351** | **机器人** | `RobotSchemaMigrator` |
| 296–299 | **预留（未分配）** | 新大模块优先用此段 |
| 300–309、320–349 | 收银培训 | `TrainSchemaMigrator` |
| 352–354、370+ | 预留 | 新模块 |

## GEO 自动监测（355–369）

| ID | 名称 | 备注 |
|----|------|------|
| 355 | 自动监测 | **唯一可见入口**，父=100，path=`geo/auto`，`geo:auto:result:list` |
| 356 | 监控问题库（已下线） | 原 `geo/auto/questions`，`is_active=0`，交互合并进 355 |
| 357 | 问题新增 | 按钮 `geo:auto:question:add`，父=355 |
| 358 | 问题编辑 | 按钮 `geo:auto:question:edit`，父=355 |
| 359 | 问题删除 | 按钮 `geo:auto:question:delete`，父=355 |
| 360 | 监测任务（已下线） | 原 `geo/auto/tasks`，`is_active=0`，交互合并进 355 |
| 361 | 任务新增 | 按钮 `geo:auto:task:add`，父=355 |
| 362 | 任务编辑 | 按钮 `geo:auto:task:edit`，父=355 |
| 363 | 任务删除 | 按钮 `geo:auto:task:delete`，父=355 |
| 364 | 任务运行 | 按钮 `geo:auto:task:run`，父=355 |
| 365 | 问题监控（已下线） | 原 `geo/auto/results`，`is_active=0`，交互合并进 355 |
| 366–369 | 空闲（GEO 自动监测下一菜单从 366 起） | P2 预留：结果导出等 |

## 招聘 HR（200–249、261–279）

| ID | 名称 | 备注 |
|----|------|------|
| 200 | 招聘管理 | 目录 |
| **203** | **候选人** | `hr/application`，流程中的投递；点姓名打开人才档案 |
| 201–227、230–249 | 各 HR 子菜单/按钮 | 见 `HrSchemaMigrator#seedMenus` |
| 228–229 | 已停用 | `is_active=0` |
| **261** | **HR面试日历** | `hr/calendar` |
| **262** | **考核得分** | `hr/assessment` |
| **263** | **考核计分规则（已废弃下线）** | 原 `hr/kpi-rule`，改按岗位按月任务要求 |
| **264** | **考核计分规则编辑（已废弃下线）** | 按钮 |
| **265** | **需求操作日志** | 按钮 `hr:requisition:log`，仅招聘管理员 |
| **266** | **月度任务要求** | 按钮 `hr:requisition:task`，仅招聘管理员可改 |
| **267** | **调整阶段** | 按钮 `hr:application:stage`，候选人行内与档案抽屉 |
| **268** | **阶段调整记录** | 按钮 `hr:application:stage-log`，候选人工具栏 |
| **269** | **黑名单人才库** | `hr/blacklist`，`hr:blacklist:list` |
| **270** | **移入黑名单** | 按钮 `hr:blacklist:in`，候选人批量移入 |
| **271** | **移出黑名单** | 按钮 `hr:blacklist:out` |
| **272** | **黑名单记录** | 按钮 `hr:blacklist:log`，弹窗查看移入移出 |
| **273** | **人才库** | `hr/talent`，权限复用 `hr:application:list`，按人归档 |
| **274–279** | **空闲（HR 下一菜单从 274 起）** | |

## 系统扩展 · 乐享（280–289）

| ID | 名称 | 备注 |
|----|------|------|
| **280** | **乐享知识库** | 父=1，path=`lexiang`，`system:lexiang:list` |
| **281** | **乐享配置保存** | 按钮 `system:lexiang:edit` |
| **282** | **企得宝开放平台** | 父=1，path=`debao`，`system:debao:list` |
| **283** | **企得宝配置保存** | 按钮 `system:debao:edit` |
| **284–289** | **空闲（乐享下一菜单从 284 起）** | 成员帐号绑定在 280 页面内，不另占菜单 |

## 机器人（250–260、290–295）— 禁止他模块占用

| ID | 名称 |
|----|------|
| 250 | 机器人（目录） |
| 251–260 | 意图/会话/消息/链接监控及按钮 |
| **290** | **导单配置** | `robot/order-config/index`，`robot:order-config:list` |
| **291** | **导单配置保存** | 按钮 `robot:order-config:edit` |
| **292** | **清除测试数据** | 按钮 `robot:order-config:purge`，只清王方扬与三机器人的测试对话 |
| **293** | **按订单号查企得宝订单** | 按钮 `robot:order-config:probe`，与 ERP 订单助手同一条查单链路 |
| **294** | **收集信息** | `robot/order-collected/index`，`robot:collect:list`，发货单、小灵通、ERP 订单助手 |
| **295** | **删除空收集** | 按钮 `robot:collect:purge`，删除没有收件人、商品和地址的记录 |
| **350** | **手动收录** | 按钮 `robot:collect:add`，父=294。把漏掉的订单原文按群内 @ 写入指定群 |
| **351** | **改正收集** | 按钮 `robot:collect:edit`，父=294。改正识别错的收货人、地址、商品、数量，并改写原文 |

机器人下一张菜单不要占用 **296–299**。350 手动收录，351 改正收集。352–354 仍预留。

## 新增菜单检查清单

1. 打开本文件，确认目标 ID **未被占用**且落在本模块号段。  
2. 更新本文件「已占用」行，并如有需要更新 `SysMenuIdRanges`。  
3. SchemaMigrator 使用 `SysMenuSeedSupport.upsert(jdbc, Owner.XXX, id, …)`，不要裸写 `INSERT … ON DUPLICATE`。  
4. 本地启动看日志：不应出现「拒绝覆盖菜单」；审计应「号段审计通过」。

## 历史事故

- 曾用 `menu_id=250` 种子「HR面试日历」，与机器人顶级菜单冲突 → 已迁到 **261**，并由 `repairCalendarMenuIdConflict` 交还 250。
