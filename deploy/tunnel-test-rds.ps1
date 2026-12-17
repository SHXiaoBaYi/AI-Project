# 本机经测试 ECS 转发到「测试」RDS 内网（避免误连生产）
# 用法：另开一个终端保持运行，再启动 BackEnd（profile=local）
#   .\deploy\tunnel-test-rds.ps1
param(
  [string]$Identity = (Join-Path $env:USERPROFILE '.ssh\xby-test-ecs'),
  [string]$EcsHost = '47.117.132.161',
  [string]$EcsUser = 'root',
  [int]$LocalPort = 13306,
  [string]$RdsInternalHost = 'rm-uf64y725h1ufca0jk.mysql.rds.aliyuncs.com',
  [int]$RdsPort = 3306
)

$ErrorActionPreference = 'Stop'
$bash = 'C:\Program Files\Git\bin\bash.exe'
if (-not (Test-Path $bash)) {
  throw "找不到 Git Bash: $bash"
}

Write-Host "==> 本机 127.0.0.1:${LocalPort} -> ${EcsHost} -> ${RdsInternalHost}:${RdsPort}"
Write-Host "    保持此窗口运行；BackEnd application-local.yml 已指向该端口"
Write-Host "    按 Ctrl+C 结束隧道"
$env:ECS_HOST = $EcsHost
$env:ECS_USER = $EcsUser
$env:RDS_INTERNAL_HOST = $RdsInternalHost
$env:LOCAL_PORT = "$LocalPort"
if (Test-Path $Identity) {
  $env:ECS_IDENTITY = $Identity
}
& $bash -lc "bash '/d/AI-XBY/AI-Project/deploy/tunnel-test-rds.sh'"
