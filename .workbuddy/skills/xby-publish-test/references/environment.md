# 测试环境速查（xby-publish-test）

## 目标环境

| 项 | 值 |
|---|---|
| ECS 公网 | `47.117.132.161` |
| 访问协议 | HTTP（`http://47.117.132.161/shxby/`） |
| Spring profile | `test`（ECS）/ `local`（本机直连测试 RDS 外网） |
| RDS | `rm-uf64y725h1ufca0jk`（库 `base_admin`，账号 `shxby`） |
| 部署目录 | `/opt/xby-admin` |
| 后端 jar | `/opt/xby-admin/base-admin-1.0.0.jar` |
| systemd 单元 | `deploy/xby-admin-test.service` → `/etc/systemd/system/xby-admin.service` |
| nginx 配置 | `deploy/nginx-xby-admin.conf` → `/etc/nginx/conf.d/xby-admin.conf` |

## 发布脚本

- 主脚本：`deploy/publish-ecs.sh test`（也可用 `ECS_ENV=test` 或 `./deploy/publish-ecs-test.sh`）。
- 脚本对 `test` 会自动 `source deploy/.ecs-test.local`；对 `prod` 不会，所以那里必须用环境变量。
- 认证二选一（写入 `deploy/.ecs-test.local`，该文件 gitignored）：
  - `export SSHPASS='测试 ECS root 密码'`（需本机安装 `sshpass`）；
  - `export ECS_IDENTITY="$HOME/.ssh/你的测试机.pem"`（推荐，脚本加 `IdentitiesOnly=yes`）。
- 参考模板：`deploy/.ecs-test.local.example`。

## 本机构建环境探测

本机可能没有系统级 JDK/Maven/Node。按以下顺序探测，**不要写死路径**：

```bash
command -v mvn && mvn -v          # 有系统 Maven 则直接用
command -v java && java -version  # 需 Java 21
command -v pnpm && node -v        # 前端工具链
```

若无系统 Maven，探测便携版并 `export`（历史/脚本中出现过的位置）：

- `D:/AI-XBY/.tools/apache-maven-3.9.11`（Windows 历史环境）
- `/tmp/apache-maven-3.9.16/bin`（见 `scripts/start-local-backend.sh`）
- `$HOME/bin`、`$HOME/tools/` 下的 `apache-maven-*`

找到后执行 `export JAVA_HOME=<jdk21 根> && export PATH="$JAVA_HOME/bin:<mvn>/bin:$PATH"`，再 `unset SERVER__PORT`。

## 已知坑（务必遵守）

1. `SERVER__PORT` 环境变量（如宿主自带的 `54943`）会覆盖 Spring 的 `server.port=8080`，导致本地启动/联调端口错乱 —— 构建或启动前 `unset SERVER__PORT`。
2. 前端构建必须 `VITE_BASE=/shxby/`。`package.json` 的 `build` 是 `tsc -b && vite build`，仓库既有页面（`style-pack`、`yearly-target`、`hr/*`、`train/*`）存在历史类型错误；被阻塞时用 `VITE_BASE=/shxby/ npx vite build` 产出产物。
3. 修改 `FrontEnd/` 下文件后按 `CLAUDE.md` 约定跑 `npx prettier --write <file>`。
4. `.ecs-test.local`、`deploy/.schema-migrate-ok`、`FrontEnd/node_modules/.vite`（缓存被拦时 `rm -rf`）均为本地产物，勿提交。
5. 测试机没有生产 HTTPS 证书，**不要**把 `nginx-xby-admin-prod.conf` 发到测试环境。

## 冒烟端点

```bash
curl -s -o /dev/null -w '%{http_code}\n' http://47.117.132.161/shxby/
curl -s -o /dev/null -w '%{http_code}\n' -X POST \
  http://47.117.132.161/shxby/api/auth/login \
  -H 'Content-Type: application/json' -d '{}'
```

- 首页应 200；登录接口空 body 返回业务错误但 HTTP 200 属正常。
- 服务日志（在 ECS 上）：`journalctl -u xby-admin -n 50 --no-pager -o cat`。

## 回滚

- 应用回滚：检出上一版提交，重新执行本 skill 的构建+发布步骤。
- 不要在生产/测试库手工回滚 SchemaMigrator 变更；结构以 Git 中的 Migrator 为准（见 `deploy/ENV.md`）。
