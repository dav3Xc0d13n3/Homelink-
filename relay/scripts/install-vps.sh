#!/usr/bin/env bash
set -euo pipefail

if [[ "${EUID}" -ne 0 ]]; then
  echo "Please run as root (sudo bash scripts/install-vps.sh)" >&2
  exit 1
fi

ALLOW_SSH="${HOMELINK_RELAY_ALLOW_SSH:-false}"

echo "[1/5] Installing WireGuard tools, iptables, nftables, and iproute2..."
if command -v apt-get >/dev/null 2>&1; then
  apt-get update
  apt-get install -y --no-install-recommends wireguard-tools iptables nftables iproute2 ca-certificates
elif command -v dnf >/dev/null 2>&1; then
  dnf install -y wireguard-tools iptables-nft nftables iproute ca-certificates
elif command -v apk >/dev/null 2>&1; then
  apk add --no-cache wireguard-tools iptables nftables iproute2 ca-certificates
else
  echo "Unsupported package manager. Install wireguard-tools, iptables/nftables, and iproute2 manually." >&2
  exit 1
fi

echo "[2/5] Enabling IPv4 packet forwarding persistently..."
cat >/etc/sysctl.d/99-homelink-relay.conf <<'EOF'
net.ipv4.ip_forward=1
EOF
sysctl --system >/dev/null

echo "[3/5] Building or installing homelink-relay binary..."
if [[ -f "./cmd/homelink-relay/main.go" ]] && command -v go >/dev/null 2>&1; then
  CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /usr/local/bin/homelink-relay ./cmd/homelink-relay
elif [[ -f "./homelink-relay" ]]; then
  install -m 0755 ./homelink-relay /usr/local/bin/homelink-relay
else
  echo "Warning: Go compiler not installed and no prebuilt ./homelink-relay binary found; install binary to /usr/local/bin/homelink-relay."
fi

mkdir -p /etc/homelink-relay /var/lib/homelink-relay
chmod 700 /var/lib/homelink-relay

if [[ ! -f /etc/homelink-relay/config.json ]]; then
  cat >/etc/homelink-relay/config.json <<EOF
{
  "data_dir": "/var/lib/homelink-relay",
  "link_interface": "wg-link",
  "link_cidr": "10.77.0.1/24",
  "gateway_link_ip": "10.77.0.2/32",
  "link_port": 51821,
  "public_wg_port": 51820,
  "wan_interface": "auto",
  "allow_ssh": ${ALLOW_SSH}
}
EOF
  chmod 600 /etc/homelink-relay/config.json
fi

echo "[4/5] Initializing VPS WireGuard relay keypair (0600)..."
if [[ -x /usr/local/bin/homelink-relay ]]; then
  /usr/local/bin/homelink-relay init --config /etc/homelink-relay/config.json
fi

echo "[5/5] Installing systemd unit..."
cat >/etc/systemd/system/homelink-relay.service <<'EOF'
[Unit]
Description=HomeLink CGNAT VPS WireGuard Relay
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=/usr/local/bin/homelink-relay serve --config /etc/homelink-relay/config.json
Restart=always
RestartSec=3
AmbientCapabilities=CAP_NET_ADMIN CAP_NET_RAW
CapabilityBoundingSet=CAP_NET_ADMIN CAP_NET_RAW
NoNewPrivileges=true

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now homelink-relay

echo ""
echo "HomeLink VPS relay installed."
echo "Next steps:"
echo "  1. Note your VPS public IP and Relay Public Key printed above (or run: homelink-relay status)"
echo "  2. On your home gateway, run: homelink-gateway relay-setup"
echo "  3. On this VPS, register the gateway key: homelink-relay add-gateway <gateway_wg_relay_public_key>"
