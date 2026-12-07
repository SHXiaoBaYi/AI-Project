---
name: xby-publish-test
description: 当用户要求把 AI-Project（base-admin，Spring Boot + React 管理系统）发布、部署、上线到「测试」环境时使用本 skill。覆盖本地构建前后端、配置测试 ECS 的 SSH 认证、执行 deploy/publish-ecs.sh test、以及发布后的冒烟验证。触发词：发布测试、部署测试环境、发到测试服、publish test、deploy test、发测试、发布到 47.117.132.161。生产环境发布请勿使用本 skill，改用 xby-publish-prod。
agent_created: true
---

# 发布到测试环境（xby-publish-test）

## 概述

把本地已构建的前后端产物发布到测试 ECS（`47.117.132.161`，HTTP，profile=`test`）。本 skill 负责编排项目自带的 `deploy/publish-ecs.sh test`，不重复实现发布逻辑。脚本会上传 jar、nginx/systemd 配置、前端 dist，reload nginx 并重启后端；测试环境不强制等待 SchemaMigrator 就绪标记，但迁移器仍会幂等执行。

## 何时使用

- 用户明确要求发布/部署到测试环境、测试服。
- 用户给出触发词：发布测试、发测试、deploy test、publish test。
- **不要**用于生产发布；一旦涉及生产或上线到 `47.117.113.28`，改用 `xby-publish-prod`。

## 关键约束（动手前先读 references/environment.md）

1. **先定位项目根**：以同时含 `BackEnd/`、`FrontEnd/`、`deploy/` 的目录为根，默认 `/Users/wangfangyang/Desktop/work/xby/AI-Project`。所有命令在该根目录下执行。
2. **构建后端前**必须 `unset SERVER__PORT`（宿主环境自带的 `SERVER__PORT` 会覆盖 8080 导致端口冲突），并确认 `JAVA_HOME`/`mvn` 可用（探测方法见 reference）。
3. **构建前端**必须带 `VITE_BASE=/shxby/`，否则资源路径会指向 `/` 导致页面白屏。若 `pnpm build` 因仓库既有页面的 `tsc -b` 历史类型错误失败，改用 `VITE_BASE=/shxby/ npx vite build` 直接产出 dist。
4. **认证**：测试环境用 `deploy/.ecs-test.local`（gitignored）提供 `SSHPASS` 或 `ECS_IDENTITY`；脚本会自动 source。缺失时提示用户从 `.ecs-test.local.example` 复制并填写，不要臆造密钥。
5. **绝不提交真实密钥**；`.ecs-test.local`、`.schema-migrate-ok` 均为本地产物，不纳入 git。

## 工作流

### 步骤 0：确认发布意图与当前状态

- 确认用户目标是测试环境；如含糊，先向用户确认。
- 执行 `git status --short` 与 `git rev-parse --short HEAD`，记录本次发布的代码版本，并告知用户工作区是否有未提交改动。

### 步骤 1：检查构建环境

- `command -v mvn` 与 `mvn -v` 确认 Maven 可用（含 Java 21）；不可用时按 reference 探测便携 Maven/JDK 并 `export JAVA_HOME`、`export PATH`。
- `command -v pnpm && node -v` 确认前端工具链可用。

### 步骤 2：构建后端 jar

```bash
cd <项目根>/BackEnd
unset SERVER__PORT
mvn -DskipTests package
```

确认产出 `BackEnd/target/base-admin-1.0.0.jar`。

### 步骤 3：构建前端 dist

```bash
cd <项目根>/FrontEnd
VITE_BASE=/shxby/ pnpm build
# 若 tsc -b 历史类型错误阻塞，改用：
# VITE_BASE=/shxby/ npx vite build
```

确认产出 `FrontEnd/dist/index.html`。

### 步骤 4：配置 SSH 认证

- 检查 `deploy/.ecs-test.local` 是否存在；不存在则提示用户复制 `deploy/.ecs-test.local.example`，二选一填写 `SSHPASS`（需本机 `sshpass`）或 `ECS_IDENTITY`（私钥路径）。
- 不在对话中回显密钥内容。

### 步骤 5：执行发布

```bash
cd <项目根>
./deploy/publish-ecs.sh test
# 等价：./deploy/publish-ecs-test.sh
```

观察脚本输出：上传 jar → nginx/systemd → 前端 tar-pipe → reload nginx + 重启 → 打印 `UPLOAD_DONE`。测试环境不会等待 `PROD_RELEASE_READY`，属正常。

### 步骤 6：冒烟验证

发布结束后验证（脚本末尾也会提示）：

```bash
curl -s -o /dev/null -w '%{http_code}\n' http://47.117.132.161/shxby/
curl -s -o /dev/null -w '%{http_code}\n' -X POST \
  http://47.117.132.161/shxby/api/auth/login \
  -H 'Content-Type: application/json' -d '{}'
```

两个端点都应返回 `200`（登录接口空 body 返回业务错误码但 HTTP 200 属正常）。如后端异常，让用户/RSA 用 `journalctl -u xby-admin -n 50 --no-pager` 排查（本机无 SSH 时提示用户在测试 ECS 上执行）。

### 步骤 7：汇报

给出：发布版本 SHA、目标地址、冒烟结果、是否跳过 tsc、以及需要用户确认的事项。

## 失败与回滚

- **构建失败**：区分 Maven/Node 环境问题与代码编译错误；类型错误属仓库历史债时按步骤 3 的 fallback 处理。
- **上传/SSH 失败**：核对认证方式（密钥或 `sshpass`）、ECS 公钥、网络；不要反复重试生产式门禁。
- **发布后服务异常**：测试环境可直接重新发布上一版提交（先 `git checkout` 到旧提交再走本流程），或请用户在 ECS 上回滚 jar。_schema 变更请勿在测试库手工回滚。

## 参考

- 环境常量、认证细节、冒烟与坑位清单：`references/environment.md`
- 环境总说明：`deploy/ENV.md`（项目根目录，发布前可对照）
