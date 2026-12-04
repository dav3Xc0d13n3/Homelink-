# HomeLink Troubleshooting Guide

When a connection fails, HomeLink maps the failure to a clear error title on the **Home** screen and in **Diagnostics**. Use the sections below to diagnose and resolve each issue.

---

## 1. Home Router Offline
**What it means:** Your home router, Raspberry Pi / mini PC, or `homelink-gateway` service is powered off, unplugged from Ethernet/Wi-Fi, or unreachable on the home LAN.

**Likely causes:**
- Home power or ISP outage.
- Gateway host rebooted without auto-starting Docker or `systemd`.
- Gateway LAN IP changed because DHCP reservation wasn't set.

**How to fix:**
1. At home, verify the router and gateway machine have power and network link lights.
2. Check gateway service status:
   - Docker: `docker ps -a | grep homelink-gateway` and `docker logs --tail 50 homelink-gateway`
   - systemd: `sudo systemctl status homelink-gateway`
3. Run `homelink-gateway doctor` on the gateway host and verify `Pairing API LAN Bind` and `WireGuard Interface` show `[PASS]`.

---

## 2. Gateway Unreachable
**What it means:** Your phone has internet access, but cannot resolve your home endpoint or reach UDP port `51820`.

**Likely causes:**
- DDNS hostname is missing, misspelled, or points to an outdated home public IP.
- Router port forwarding for `51820/udp` is missing, pointed at the wrong LAN IP, or set to `TCP` instead of `UDP`.
- Host firewall (`ufw`, `nftables`, `iptables`) on the gateway Linux box drops `51820/udp`.
- Your ISP uses **CGNAT** (see Section 8 below).

**How to fix:**
1. Run `homelink-gateway doctor` on your home machine and check `Public Endpoint / DDNS` and `CGNAT / Public IP Check`.
2. Confirm your router forwards **UDP** port `51820` to your gateway's fixed LAN IP.
3. On Ubuntu/Debian with `ufw`, allow UDP: `sudo ufw allow 51820/udp`.
4. Confirm `"public_endpoint"` in `/etc/homelink/config.json` (or `HOMELINK_PUBLIC_ENDPOINT` in `docker-compose.yml`) is your public DDNS hostname, not a private `192.168.x.x` address.

---

## 3. Invalid Pairing
**What it means:** No valid paired gateway configuration exists on the phone, or the pairing QR/6-digit code was rejected during setup.

**Likely causes:**
- You tried pairing while on mobile data instead of home Wi-Fi (`Not on home Wi-Fi`).
- The 6-digit code or QR token expired (5-minute TTL) or was already used once.
- Too many wrong 6-digit attempts triggered the gateway's 15-minute lockout (`HTTP 429`).
- The TLS fingerprint typed manually didn't match the gateway's self-signed cert (`Certificate mismatch`).

**How to fix:**
1. Connect your phone to your home Wi-Fi network.
2. Generate a fresh QR/token on your gateway: `homelink-gateway pair`.
3. Scan the QR code within 5 minutes (or copy the exact URL, 6-digit code, and `sha256/...` fingerprint).
4. If you tripped the bad-token lockout, wait 15 minutes or restart the gateway container/service on your LAN.

---

## 4. Authentication Failure
**What it means:** The WireGuard handshake or local key loading failed because the peer key is missing, revoked, or expired on the gateway.

**Likely causes:**
- Your device's 30-day session expired (`session_days` elapsed) and the gateway's 60-second reaper removed the peer.
- Your device was revoked via `homelink-gateway revoke <device_id>`.
- Keys were regenerated on either the phone or gateway after pairing.

**How to fix:**
1. Check `homelink-gateway devices` on the gateway to see whether your device shows `ACTIVE`, `EXPIRED`, or `REVOKED`.
2. Check **Session Expiry** in the HomeLink app's **Settings** tab.
3. On home Wi-Fi, tap **Unpair this device** in Settings (or re-run **Pair**) and scan a fresh QR from `homelink-gateway pair`.

---

## 5. No Mobile Data Connectivity
**What it means:** The phone has no active cellular or Wi-Fi uplink, or Low Data Connect rules forbid using the current network.

**Likely causes:**
- Airplane mode is enabled, mobile data is turned off, or SIM has no active data connection.
- **Wi-Fi Only** mode is enabled (or **Mobile data allowed** is disabled) under **Settings → Low Data Connect** while you are on cellular.

**How to fix:**
1. Verify normal web browsing works with the VPN disconnected.
2. Check **Settings → Low Data Connect**: if you want to connect over cellular, disable **Wi-Fi only** and enable **Mobile data allowed**.

---

## 6. Carrier Blocks the Connection
**What it means:** Normal HTTPS works on your cellular network or public Wi-Fi, but WireGuard UDP packets to your home endpoint receive no handshake reply.

**Likely causes:**
- A restrictive cellular carrier, hotel, campus, or corporate Wi-Fi firewall drops outbound UDP on port `51820` (or all non-DNS UDP).

**How to fix:**
1. Test from a different Wi-Fi network or cellular connection to confirm whether the restriction is specific to one network.
2. Try changing `wg_port` on the gateway (e.g., `4500` or `5353` UDP) and updating your router port forward, then re-pair.
3. If all UDP is blocked on that network, use an external TCP/WireGuard relay VPS if you run one (see `LIMITATIONS.md`).

---

## 7. Tunnel Connection Timeout
**What it means:** Either the WireGuard handshake did not complete within 10 seconds, or the handshake succeeded (`VERIFYING_INTERNET`) but the post-handshake HTTPS `generate_204` check through the home tunnel failed.

**Likely causes:**
- Packet loss or high latency on the mobile uplink during handshake.
- Handshake succeeded, but the gateway isn't forwarding/NATing traffic out to the internet (`Internet verification failed`).

**How to fix:**
1. If the error says **Internet verification failed**, run `homelink-gateway doctor` at home and verify:
   - `[PASS] IPv4 Forwarding` (`net.ipv4.ip_forward = 1`)
   - `[PASS] NAT Masquerade` (`iptables -t nat -C POSTROUTING -s 10.66.0.0/24 -o <wan> -j MASQUERADE`)
   - Confirm `wan_interface` in `/etc/homelink/config.json` matches your gateway's actual outbound interface (run `ip route show default`).
2. Tap **Run checks** on the **Diagnostics** tab to see whether the failure is before or after handshake.

---

## 8. CGNAT (Carrier-Grade NAT)
**What it means:** Your home ISP assigns your router a shared address in `100.64.0.0/10` instead of a real public IPv4 address. Inbound connections from the internet cannot reach your router's port forward.

**How to detect it:**
Run `homelink-gateway doctor`. It warns you automatically if your WAN IP is in `100.64.0.0/10` or if your router's external IP differs from your DDNS IP.

**How to fix:**
1. Ask your ISP for a public IPv4 address (some ISPs disable CGNAT for free or a small fee on request).
2. Otherwise, deploy a minimal VPS relay with a public IPv4 address where your home gateway initiates an *outbound* connection to the VPS (see `LIMITATIONS.md`).

---

## Using the Diagnostics Screen & Redacted Report

1. Open the **Diagnostics** tab and tap **Run checks**.
2. HomeLink runs 8 sequential live checks with timeouts (gateway reachability, WireGuard auth/handshake, tunnel interface, through-tunnel HTTPS `generate_204`, routing mode, mobile data split, gateway `/status`, and latency sparkline).
   - *Note:* When querying `/status` from the phone, `HTTP 401` confirms the gateway HTTPS server is alive—the admin bearer token is intentionally kept only on the gateway host.
3. Tap **Copy diagnostic report** to copy a plain-text summary to your clipboard.
   - `DiagnosticReportFormatter` automatically redacts public IPv4/IPv6 addresses (e.g., `198.51.x.x`), bearer tokens, SHA-256 fingerprints, and WireGuard keys before copying so it is safe to share when debugging.
