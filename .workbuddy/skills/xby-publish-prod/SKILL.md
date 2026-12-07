---
name: xby-publish-prod
description: 当用户要求把 AI-Project（base-admin，Spring Boot + React 管理系统）发布、部署、上线到「生产」环境时使用本 skill。覆盖发布前强制确认门禁、生产变更检测（detect-prod-delta）、本地构建前后端、配置 ECS 认证、执行 deploy/publish-ecs.sh prod、等待 SchemaMigrator 就绪（PROD_RELEASE_READY）、基线记录与回滚指引。触发词：发布生产、发生产、上线、deploy prod、publish prod、发布到 47.117.113.28。测试环境发布请勿使用本 skill，改用 xby-publish-test。
agent_created: true
---

# 发布到生产环境（xby-publish-prod）

## 概述

把本地已构建的前后端产物发布到生产 ECS（`47.117.113.28`，HTTPS，profile=`prod`）。这是**高风险操作**：脚本会自动对比上次生产基线与当前代码，检测表结构/初始化数据/默认值回填变更，发现未挂到 SchemaMigrator 的 SQL 直接中止；发布后必须等待 SchemaMigrator 就绪标记才写入新基线。本 skill 只编排项目自带的 `deploy/publish-ecs.sh prod`，不重复实现发布逻辑。

## 何时使用

- 用户明确要求发布/部署/上线到生产环境、生产服。
- 用户给出触发词：发布生产、发生产、deploy prod、publish prod、上线。
- **不要**用于测试发布；涉及 `47.117.132.161` 时用 `xby-publish-test`。

## 硬门禁（任何一条不满足都不得继续）

1. **用户明确确认**：发布生产前必须向用户复述「目标=生产 47.117.113.28、版本 SHA、是否含数据库结构变更」并取得肯定答复。绝不默认打生产，绝不因"顺手"或"先上看看"而发生产。
2. **测试验收通过**：确认该版本已在测试环境验证（必要时询问用户）。
3. **工作区干净**：`git status --short` 无未提交改动（本地产物除外），版本可追溯。
4. **变更检测通过**：`detect-prod-delta` 退出码 0、`UNWIRED=0`；若为 2（存在未挂接 SQL）立即中止并报告。
5. **生产加固到位**：`application-prod.yml` 关闭 Swagger/SQL 日志；样例灌数开关（`geo.seed`/`hr.seed`/`demo.seed`）保持关闭。

详细环境常量与坑位见 `references/environment.md`。

## 工作流

### 步骤 0：发布前确认与状态检查

- 执行门禁 1-3：`git rev-parse HEAD`、`git status --short`、读取 `deploy/.last-prod-commit` 上次基线，向用户复述并取得确认。
- 记录将发布的 `CURRENT_SHA`。

### 步骤 1：生产变更检测

```bash
cd <项目根>
LAST_SHA=$(awk -F= '$1=="SHA" {print $2; exit}' deploy/.last-prod-commit)
LAST_PROD_SHA="$LAST_SHA" ./deploy/detect-prod-delta.sh
```

- 读取 `deploy/.prod-delta.report`：关注 `NEED_APPLY`、`NEED_SCHEMA`、`NEED_DATA`、`NEED_DEFAULT`、`UNWIRED`。
- `UNWIRED=1` → 有 SQL 未挂到 `*SchemaMigrator`，**中止发布**，提示用户把 SQL 写入 Migrator 或标记「仅作说明」。
- `NEED_APPLY=1` → 本次含结构/初始化/默认值逻辑，发布后脚本会等待 `PROD_RELEASE_READY`，务必关注。

> 说明：`publish-ecs.sh prod` 内部也会自动跑一次检测并据此决定是否等待 Migrator；此处先跑是为了让用户先行审阅变更。

### 步骤 2：检查构建环境

- `mvn -v`（Java 21）、`pnpm`/`node -v`；不可用时按 reference 探测便携版并 `export JAVA_HOME`/`PATH`。

### 步骤 3：构建后端 jar

```bash
cd <项目根>/BackEnd
unset SERVER__PORT
mvn -DskipTests package
```

确认 `BackEnd/target/base-admin-1.0.0.jar` 产出。

### 步骤 4：构建前端 dist

```bash
cd <项目根>/FrontEnd
VITE_BASE=/shxby/ pnpm build
# 若 tsc -b 历史类型错误阻塞，改用：
# VITE_BASE=/shxby/ npx vite build
```

确认 `FrontEnd/dist/index.html` 产出。注意修改过前端文件须按 `CLAUDE.md` 跑 prettier。

### 步骤 5：配置 ECS 认证

生产**不会** source `.ecs-test.local`，认证只能来自环境变量，二选一：

```bash
export ECS_IDENTITY="/path/to/prod.pem"   # 推荐
# 或 export SSHPASS='生产 ECS root 密码'  # 需 sshpass
```

绝不回显密钥；绝不把生产密钥写进仓库文件或对话记录。

### 步骤 6：执行生产发布

```bash
cd <项目根>
./deploy/publish-ecs.sh prod
```

脚本依次：检测变更 → 上传 jar → 上传 `nginx-xby-admin-prod.conf` + `xby-admin.service` → 前端 tar-pipe → 清除 `.schema-migrate-ok` → reload nginx + 重启 → **轮询最多 24×5s 等待 `PROD_RELEASE_READY`** → 写入新基线 `deploy/.last-prod-commit` 与 ECS `/opt/xby-admin/.prod-release` → 打印 `UPLOAD_DONE https://47.117.113.28/shxby/`。

- 若出现 `schema migrate failed` 或等待超时，脚本非零退出：**不要忽略**，提示用户查 `journalctl -u xby-admin`，且此时基线尚未更新。
- 超时并不代表服务一定失败，只是 Migrator 未在窗口内就绪；需人工确认后再决定重试或回滚。

### 步骤 7：冒烟验证

```bash
curl -s -o /dev/null -w '%{http_code}\n' https://47.117.113.28/shxby/
curl -s -o /dev/null -w '%{http_code}\n' -X POST \
  https://47.117.113.28/shxby/api/auth/login \
  -H 'Content-Type: application/json' -d '{}'
```

首页应 200；登录接口空 body 返回业务错误但 HTTP 200 属正常。必要时请有 ECS 权限的用户查 `journalctl -u xby-admin -n 50 --no-pager -o cat`。

### 步骤 8：汇报

给出：发布 SHA、上次基线、变更检测摘要（NEED_APPLY/SCHEMA/DATA/DEFAULT）、Migrator 是否就绪、冒烟结果、基线是否已更新、以及遗留事项。

## 回滚

- **应用回滚**：检出上一稳定提交，按本流程重新构建发布（禁止跳过变更检测门禁）。
- **数据库变更**：不要在库上手工回滚 Migrator 结果；结构以 Git 中的 `*SchemaMigrator` 为准，见 `deploy/ENV.md`。
- **基线**：`deploy/.last-prod-commit` 与 ECS `.prod-release` 由脚本维护；回滚发布后基线会同步更新。

## 参考

- 环境常量、认证、Migrator 机制与坑位清单：`references/environment.md`
- 环境总说明：`deploy/ENV.md`（项目根目录）
