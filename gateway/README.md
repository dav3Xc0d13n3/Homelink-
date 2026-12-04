# HomeLink Gateway (`gateway/`)

Self-hosted WireGuard home gateway in a single static Go binary (`arm64` + `amd64`) for Raspberry Pi and Linux mini PCs. It manages `wg0`, IP forwarding, NAT masquerading, peer lifecycle, and a **LAN-only HTTPS pairing/admin API** (`POST /pair`, `GET /status`, `DELETE /devices/{id}`).

---

## 1. Quick Start with Docker

> **Note:** Router firmware flashing is **not** required. Run this container on any always-on Raspberry Pi, mini PC, or home server on your LAN. (Optional: if you run OpenWrt on your router directly, you can compile `homelink-gateway` for your OpenWrt architecture or forward UDP to a Pi/mini PC.)

### Option A: `docker run`

```bash
docker buildx build --platform linux/arm64,linux/amd64 -t homelink-gateway:latest .

docker run -d \
  --name homelink-gateway \
  --restart unless-stopped \
  --network host \
  --cap-add NET_ADMIN \
  --cap-add SYS_MODULE \
  --device /dev/net/tun:/dev/net/tun \
  --sysctl net.ipv4.ip_forward=1 \
  -e HOMELINK_PUBLIC_ENDPOINT="your-home.duckdns.org" \
  -v homelink_data:/var/lib/homelink \
  homelink-gateway:latest
```

### Option B: `docker compose`

1. Edit `HOMELINK_PUBLIC_ENDPOINT` in `docker-compose.yml` (your DDNS hostname or static public IP).
2. Start the gateway:

```bash
docker compose up -d
```

3. Generate a single-use pairing QR + 6-digit code (expires in 5 minutes):

```bash
docker exec -it homelink-gateway homelink-gateway pair
```

4. Verify routing, NAT, and CGNAT status:

```bash
docker exec -it homelink-gateway homelink-gateway doctor
```

---

## 2. Plain Linux `systemd` Install (No Docker)

```bash
cd gateway
sudo chmod +x scripts/install-systemd.sh
sudo ./scripts/install-systemd.sh
```

Edit `/etc/homelink/config.json` to set `"public_endpoint"` (e.g. `"myhome.duckdns.org"`), then restart:

```bash
sudo systemctl restart homelink-gateway
sudo homelink-gateway doctor
sudo homelink-gateway pair
```

---

## 3. Router Port Forwarding (Required for Direct UDP)

Forward **only** the WireGuard UDP port (default `51820/udp`) to your gateway machine's static LAN IP (e.g., `192.168.1.50`):

1. Log in to your home router admin page (`192.168.1.1` or `192.168.0.1`).
2. Reserve a **DHCP Static Lease** for your Raspberry Pi / mini PC MAC address.
3. Open **Port Forwarding / Virtual Server** and add:
   - **Protocol:** `UDP` (TCP is not needed)
   - **External Port:** `51820`
   - **Internal IP:** `<gateway-LAN-IP>` (e.g. `192.168.1.50`)
   - **Internal Port:** `51820`
4. **Do NOT forward port `8443/tcp` (the pairing API).** Pairing happens strictly on home Wi-Fi over LAN.

---

## 4. CGNAT Limitation & Relay/VPS Fallback

Many cellular ISPs, fiber providers, and Starlink plans use **Carrier-Grade NAT (CGNAT)**, assigning your home router a WAN address in `100.64.0.0/10` (RFC 6598) rather than a real public IPv4 address.

- Under **CGNAT**, router port forwarding cannot receive unsolicited inbound UDP packets from the internet.
- Run `homelink-gateway doctor` to detect `100.64.0.0/10` or WAN/DDNS IP mismatches automatically.
- **Fallback when behind CGNAT**:
  1. Rent a minimal $4–$6/mo Linux VPS with a public IPv4 address (e.g., `relay.yourdomain.com:51820`).
  2. Run a stateless WireGuard/UDP relay (or WireGuard hub peer) on the VPS so your home gateway initiates an *outbound* UDP tunnel to the VPS (`PersistentKeepalive = 25`), and your phone connects through the VPS relay endpoint.
  3. Because WireGuard encrypts payloads end-to-end between your phone and home gateway (if layered) or terminates cleanly at your trusted VPS peer, no carrier sees plaintext traffic.

---

## 5. CLI Reference

```bash
# Start daemon (auto-restores wg0, NAT rules, and active non-expired peers)
homelink-gateway serve --config /etc/homelink/config.json

# Generate single-use 6-digit code & terminal QR (5-min TTL)
homelink-gateway pair

# List all paired, expired, and revoked devices
homelink-gateway devices

# Immediately revoke a device and remove it from wg0
homelink-gateway revoke <device_id>

# Diagnose forwarding, NAT masquerade, wg0, DDNS, and CGNAT
homelink-gateway doctor
```

---

## 6. Security Notes

- **Private Keys**: `wg0.key` and `tls.key` are generated locally with `0600` file permissions and never printed to stdout/logs.
- **LAN-Only Pairing & Admin API**: `ResolveLANBindIP` refuses `0.0.0.0` and non-private IPs. Only the encrypted WireGuard UDP port (`51820/udp`) faces the internet.
- **Certificate Pinning**: The pairing QR embeds the gateway's self-signed TLS SPKI SHA-256 fingerprint (`sha256/...`). The Android app pins this fingerprint before sending `/pair`.
- **Single-Use Tokens & Lockout**: Pairing codes are stored as SHA-256 hashes, verified in constant time, expire after 5 minutes, and trigger a 15-minute lockout after 5 bad attempts.
- **Authenticated Admin Endpoints**: `GET /status` and `DELETE /devices/{id}` require `Authorization: Bearer <admin_token>` from `/var/lib/homelink/admin.token` (`0600`).
- **Least-Privilege Peers & Expiry**: Every peer gets `AllowedIPs = <tunnel_ip>/32` and expires after `session_days` (default `30` days), enforced by a 60-second reaper loop.
