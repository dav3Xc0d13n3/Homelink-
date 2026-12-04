#!/usr/bin/env bash
set -euo pipefail

if [[ $EUID -ne 0 ]]; then
  echo "Run as root: sudo $0"
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GATEWAY_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

echo "[1/5] Installing WireGuard and networking packages..."
if command -v apt-get >/dev/null 2>&1; then
  apt-get update
  apt-get install -y --no-install-recommends wireguard-tools iproute2 iptables ca-certificates
elif command -v dnf >/dev/null 2>&1; then
  dnf install -y wireguard-tools iproute iptables ca-certificates
elif command -v pacman >/dev/null 2>&1; then
  pacman -Sy --noconfirm wireguard-tools iproute2 iptables ca-certificates
else
  echo "Unsupported package manager; ensure wireguard-tools, iproute2, and iptables are installed."
fi

echo "[2/5] Building static homelink-gateway binary..."
if ! command -v go >/dev/null 2>&1; then
  echo "Go 1.23+ is required to build from source, or copy a prebuilt binary to /usr/local/bin/homelink-gateway."
  exit 1
fi

pushd "$GATEWAY_DIR" >/dev/null
go mod tidy
CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /usr/local/bin/homelink-gateway ./cmd/homelink-gateway
popd >/dev/null
chmod 0755 /usr/local/bin/homelink-gateway

echo "[3/5] Preparing /etc/homelink and /var/lib/homelink..."
mkdir -p /etc/homelink /var/lib/homelink
chmod 0700 /var/lib/homelink
if [[ ! -f /etc/homelink/config.json ]]; then
  cp "$GATEWAY_DIR/config.example.json" /etc/homelink/config.json
  chmod 0644 /etc/homelink/config.json
  echo "Created /etc/homelink/config.json — set public_endpoint before pairing remote devices."
fi

echo "[4/5] Enabling IPv4 forwarding..."
cat >/etc/sysctl.d/99-homelink.conf <<'EOF'
net.ipv4.ip_forward = 1
EOF
sysctl --system >/dev/null

echo "[5/5] Installing and starting systemd service..."
cp "$GATEWAY_DIR/deploy/homelink-gateway.service" /etc/systemd/system/homelink-gateway.service
systemctl daemon-reload
systemctl enable --now homelink-gateway

echo "Done! Run 'sudo homelink-gateway doctor' and 'sudo homelink-gateway pair'."
