---
name: publish-prod
description: >-
  把当前工作区最新代码编译并发布到生产 ECS 47.117.113.28。
  Use when the user says 发生产, 发布生产, 发到生产, 发布到生产, 发布到生产环境, or 重新编译并发布生产.
---

# 发生产

用户说出触发词就立刻发布到生产，不要再确认环境，不要改发测试。发布的是磁盘上的当前代码，不要先 commit 或 push。

目标：`root@47.117.113.28`，入口 https://47.117.113.28/shxby/ 。脚本 `deploy/publish-ecs.sh prod`。凭证在 `deploy/.ecs-auth.local`（git 已忽略）。回复里不要打印 `SSHPASS`。文件不存在就停止，不要把密码写进仓库。

生产脚本会对照上次 SHA。新 SQL 没挂到 `*SchemaMigrator` 时脚本以退出码 2 中止，这时停止并说明原因，不要绕过检测。重启后必须等到 `.schema-migrate-ok` 或日志 `PROD_RELEASE_READY`。出现 `schema migrate failed` 就是发布失败。

## 编译

两条并行，都成功后再上传。缺 `BackEnd/target/base-admin-1.0.0.jar` 或 `FrontEnd/dist/index.html` 不要发。

后端，工作目录 `BackEnd`：

```powershell
$env:JAVA_HOME = 'D:\AI-XBY\dev-tools\jdk-21.0.2'
$env:MAVEN_HOME = 'D:\AI-XBY\dev-tools\apache-maven-3.9.11'
$env:Path = "$env:JAVA_HOME\bin;$env:MAVEN_HOME\bin;" + $env:Path
mvn -s 'D:\AI-XBY\dev-tools\maven-settings.xml' -DskipTests package
```

前端，工作目录 `FrontEnd`。没有 `node_modules/docx-preview` 就中止。

```powershell
$env:Path = 'D:\AI-XBY\dev-tools\node-v22.19.0-win-x64;' + $env:Path
$env:VITE_BASE = '/shxby/'
npx vite build
```

## 上传

用 Git Bash。脚本会读 `.ecs-auth.local`；本机没有 sshpass，脚本用一次性 askpass。不要自己再输入密码。

```powershell
& 'C:\Program Files\Git\bin\bash.exe' -lc 'cd /d/AI-XBY/AI-Project && bash ./deploy/publish-ecs.sh prod'
```

jar 不含 Playwright 的 `driver-bundle`。Linux Node 只在 `BackEnd/target/playwright-node` 的哈希和服务器不同时上传。看到「缺少 Playwright Linux Node」就先把上面的后端 `package` 跑完。

## 验收

脚本打出 `UPLOAD_DONE` 后，短 SSH 看 `systemctl is-active xby-admin`，并确认生产标记已就绪。再在生产机内 `curl -m 8` 检查 `/shxby/` 返回 200。不要在一条 SSH 里串公网 IP 的长 curl。卡住就停掉残留 ssh，用短命令重试。回复里给出入口地址、服务是否 active、本次是否等过表结构迁移，不要贴密码。
