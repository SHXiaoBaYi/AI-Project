#!/bin/sh
# 本机 13306 → 测试 ECS → 测试 RDS。密钥被拒时用 deploy/.ecs-auth.local 的密码。
set -eu
ROOT="$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)"
AUTH="$ROOT/deploy/.ecs-auth.local"
IDENTITY="${HOME}/.ssh/xby-test-ecs"
HOST="${ECS_HOST:-47.117.132.161}"
USER_NAME="${ECS_USER:-root}"
RDS_HOST="${RDS_INTERNAL_HOST:-rm-uf64y725h1ufca0jk.mysql.rds.aliyuncs.com}"
LOCAL_PORT="${LOCAL_PORT:-13306}"

if [ -f "$AUTH" ]; then
  set -a
  # shellcheck disable=SC1090
  . "$AUTH"
  set +a
  HOST="${ECS_HOST:-$HOST}"
  USER_NAME="${ECS_USER:-$USER_NAME}"
fi

SSH_OPTS="-o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o ServerAliveInterval=30 -o ConnectTimeout=20"
if [ -n "${ECS_IDENTITY:-}" ] && [ -f "${ECS_IDENTITY}" ]; then
  exec ssh -i "$ECS_IDENTITY" -o IdentitiesOnly=yes $SSH_OPTS -N -L "${LOCAL_PORT}:${RDS_HOST}:3306" "${USER_NAME}@${HOST}"
fi
if [ -f "$IDENTITY" ]; then
  if ssh -i "$IDENTITY" -o IdentitiesOnly=yes -o BatchMode=yes -o ConnectTimeout=8 -o StrictHostKeyChecking=accept-new "${USER_NAME}@${HOST}" "echo ok" >/dev/null 2>&1; then
    exec ssh -i "$IDENTITY" -o IdentitiesOnly=yes -o BatchMode=yes $SSH_OPTS -N -L "${LOCAL_PORT}:${RDS_HOST}:3306" "${USER_NAME}@${HOST}"
  fi
fi
if [ -z "${SSHPASS:-}" ]; then
  echo "没有可用的测试 ECS 登录方式" >&2
  exit 1
fi
PW_FILE="$(mktemp)"
ASK_FILE="$(mktemp)"
printf '%s\n' "$SSHPASS" >"$PW_FILE"
printf '#!/bin/sh\ncat "%s"\n' "$PW_FILE" >"$ASK_FILE"
chmod 600 "$PW_FILE"
chmod 700 "$ASK_FILE"
trap 'rm -f "$PW_FILE" "$ASK_FILE"' EXIT INT TERM
export SSH_ASKPASS="$ASK_FILE" SSH_ASKPASS_REQUIRE=force DISPLAY="${DISPLAY:-localhost:0}"
exec ssh -o PreferredAuthentications=password -o PubkeyAuthentication=no -o NumberOfPasswordPrompts=1 $SSH_OPTS -N -L "${LOCAL_PORT}:${RDS_HOST}:3306" "${USER_NAME}@${HOST}"
