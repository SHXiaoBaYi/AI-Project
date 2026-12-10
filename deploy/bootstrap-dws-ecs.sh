#!/usr/bin/env bash
# 在测试/生产 ECS 上安装钉钉 DWS CLI，供「生成发货单」主动拉群消息。
# 用法（在 ECS 上以 root 执行）：
#   bash bootstrap-dws-ecs.sh
# 登录（浏览器扫码，需可出网）：
#   /opt/xby-admin/bin/dws auth login
# 或从已登录的办公机拷贝 ~/.dws 到 ECS /root/.dws
set -euo pipefail

BIN_DIR=/opt/xby-admin/bin
mkdir -p "$BIN_DIR"

if [[ -x "$BIN_DIR/dws" ]]; then
  echo "已存在 $BIN_DIR/dws：$("$BIN_DIR/dws" version 2>/dev/null | head -n 1 || true)"
else
  echo "安装 dws 到 $BIN_DIR ..."
  export DWS_INSTALL_DIR="$BIN_DIR"
  export DWS_NO_SKILLS=1
  curl -fsSL https://raw.githubusercontent.com/DingTalk-Real-AI/dingtalk-workspace-cli/main/scripts/install.sh | sh
  if [[ ! -x "$BIN_DIR/dws" ]]; then
    # 安装脚本默认 ~/.local/bin，再软链一份
    if [[ -x "$HOME/.local/bin/dws" ]]; then
      ln -sf "$HOME/.local/bin/dws" "$BIN_DIR/dws"
    fi
  fi
fi

chmod +x "$BIN_DIR/dws" 2>/dev/null || true
echo "dws 路径: $(command -v dws || echo "$BIN_DIR/dws")"
"$BIN_DIR/dws" version || true
echo
echo "检查登录态："
"$BIN_DIR/dws" auth status || echo "未登录。请执行: $BIN_DIR/dws auth login"
echo
echo "完成后: systemctl daemon-reload && systemctl restart xby-admin"
