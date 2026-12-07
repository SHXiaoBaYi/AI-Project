# 生产环境速查（xby-publish-prod）

## 目标环境

| 项 | 值 |
|---|---|
| ECS 公网 | `47.117.113.28` |
| 访问协议 | HTTPS（`https://47.117.113.28/shxby/`） |
| Spring profile | `prod`（ECS 必须 `SPRING_PROFILES_ACTIVE=prod`） |
| RDS | `rm-uf6l17zg54sh9378v`（库 `base_admin`，账号 `xiaobayi0099`，内网） |
| 部署目录 | `/opt/xby-admin` |
| 后端 jar | `/opt/xby-admin/base-admin-1.0.0.jar` |
| systemd 单元 | `deploy/xby-admin.service` → `/etc/systemd/system/xby-admin.service` |
| nginx 配置 | `deploy/nginx-xby-admin-prod.conf` → `/etc/nginx/conf.d/xby-admin.conf` |
| 生产基线（本机） | `deploy/.last-prod-commit`（`SHA=` 行） |
| 生产基线（ECS） | `/opt/xby-admin/.prod-release` |
| 变更报告 | `deploy/.prod-delta.report` |

## 发布脚本与门禁

- 主脚本：`deploy/publish-ecs.sh prod`（必须显式传 `prod`，脚本拒绝空环境参数）。
- 变更检测：`deploy/detect-prod-delta.sh [LAST_SHA]`，退出码 `0` 正常 / `2` 有未挂接 SQL / `1` 用法或仓库错误。
  - 监听目录：`BackEnd/src/main/java/com/base/admin/config`、`BackEnd/src/main/resources/db`。
  - 识别标签：`SCHEMA`（建表/加列）、`DATA`（菜单/字典/初始化）、`DEFAULT`（默认值/回填）、`OPTIONAL_SEED`（可选灌数，生产默认不跑）、`UNWIRED`（SQL 未挂 Migrator）。
  - `UNWIRED=1` 时脚本 exit 2，`publish-ecs.sh` 随之 exit 2 中止发布。
- `NEED_APPLY=1` 时，脚本重启后轮询 `.schema-migrate-ok` 或日志 `PROD_RELEASE_READY`，最多 24 次 × 5 秒；成功才写新基线。

## 认证

生产不会 source `.ecs-test.local`，必须用环境变量：

```bash
export ECS_IDENTITY="/path/to/prod.pem"   # 推荐
# 或 export SSHPASS='生产 ECS root 密码'  # 需 sshpass
```

脚本 SSH 参数：`StrictHostKeyChecking=no`、`ConnectTimeout=20`、`ServerAliveInterval=5`。绝不回显密钥，绝不把密钥写进仓库。

## 本机构建环境探测

```bash
command -v mvn && mvn -v          # Java 21
command -v pnpm && node -v
```

无系统 Maven 时探测便携版（历史/脚本位置）：`D:/AI-XBY/.tools/apache-maven-3.9.11`、`/tmp/apache-maven-3.9.16/bin`、`$HOME/bin`/`$HOME/tools/`。找到后 `export JAVA_HOME=<jdk21> && export PATH="$JAVA_HOME/bin:<mvn>/bin:$PATH"`。

## 已知坑（务必遵守）

1. 构建/启动前 `unset SERVER__PORT`：宿主自带 `SERVER__PORT`（如 `54943`）会覆盖 `server.port=8080`。
2. 前端必须 `VITE_BASE=/shxby/`；`pnpm build` = `tsc -b && vite build`，仓库既有页面有历史类型错误，被阻塞时用 `VITE_BASE=/shxby/ npx vite build`。
3. 生产用 HTTPS 专用 nginx 配置 `nginx-xby-admin-prod.conf`；测试机无该 IP 证书，不可共用。
4. `application-prod.yml` 关闭 `springdoc`（api-docs/swagger-ui）与 MyBatis SQL 日志；样例灌数开关生产保持关闭。
5. 数据方向：生产 → 测试用 `sync-prod-db-to-test.sh`；测试 → 生产只允许表结构/初始化数据通过 Migrator 流转，禁止用测试库 dump 的 DDL 打生产。
6. 修改 `FrontEnd/` 后按 `CLAUDE.md` 跑 `npx prettier --write <file>`。
7. `deploy/.last-prod-commit`、`.prod-delta.report`、`.schema-migrate-ok` 是发布状态/本地产物，前者纳入版本跟踪但由脚本维护，后两者不要手工提交。

## 冒烟端点

```bash
curl -s -o /dev/null -w '%{http_code}\n' https://47.117.113.28/shxby/
curl -s -o /dev/null -w '%{http_code}\n' -X POST \
  https://47.117.113.28/shxby/api/auth/login \
  -H 'Content-Type: application/json' -d '{}'
```

首页 200；登录接口空 body 返回业务错误但 HTTP 200 属正常。服务日志（ECS 上）：`journalctl -u xby-admin -n 50 --no-pager -o cat`。

## 回滚

- 应用回滚：检出上一稳定提交重新走本流程（含变更检测门禁）。
- 数据库：不手工回滚 Migrator 结果，结构以 Git 中 Migrator 为准（见 `deploy/ENV.md`）。
