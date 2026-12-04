#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

# Acquire Android wake lock so Doze does not suspend sockets
termux-wake-lock || true

mkdir -p "$HOME/.homelink"
CONFIG_FILE="$HOME/.homelink/config.json"
BIN="$HOME/.local/bin/homelink-gateway-termux"

if ! command -v tmux >/dev/null 2>&1; then
  nohup "$BIN" serve --config "$CONFIG_FILE" >"$HOME/.homelink/gateway.log" 2>&1 &
  exit 0
fi

tmux has-session -t homelink 2>/dev/null || \
  tmux new-session -d -s homelink "\"$BIN\" serve --config \"$CONFIG_FILE\" 2>&1 | tee -a \"$HOME/.homelink/gateway.log\""
