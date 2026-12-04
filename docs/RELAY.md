# HomeLink CGNAT VPS Relay Guide (`docs/RELAY.md`)

When your home ISP uses **Carrier-Grade NAT (CGNAT)** (`100.64.0.0/10`), LTE/5G home broadband, Starlink, DS-Lite, or a locked router that cannot forward inbound UDP `51820`, your phone cannot initiate a direct WireGuard handshake to home.

HomeLink solves this with a **blind WireGuard UDP relay** (`relay/`):
- Your home gateway initiates an **outbound** WireGuard link (`wg-relay`) to a tiny Linux VPS on `10.77.0.0/24` with `PersistentKeepalive = 25`.
- The VPS forwards incoming phone WireGuard UDP packets on port `51820` over `wg-link` (`DNAT 51820 -> 10.77.0.2:51820` + `MASQUERADE` on `wg-link`) directly to `wg0` on your home gateway.
- **Your phone's WireGuard tunnel stays strictly end-to-end encrypted with your home gateway.** The VPS only forwards ciphertext.

---

## 1. VPS Requirements & Cost Notes

- **Minimum spec:** 1 vCPU, 512 MB RAM, Linux (Debian/Ubuntu/Alpine), 1 static public IPv4 address.
- **Bandwidth:** WireGuard forwards packets blindly at wire speed; idle keepalive uses ~128 bytes every 25s (< 15 MB/month).
- **Typical cost:** Free-tier or low-cost VPS ($0–$5/month) from common cloud providers; choose a region geographically close to home and your phone to minimize latency.
- **Traffic exit note:** **All internet traffic from your phone still exits via your home gateway's SIM or broadband connection** (never via the VPS's internet IP). You pay both VPS transfer (small) and home connection transfer, and your websites still see your home IP.

---

## 2. Latency Expectations

Because packets travel `Phone → VPS Relay → Home Gateway → Internet` (and back):
- Add roughly **`2 × (Phone-to-VPS + VPS-to-Home − Phone-to-Home)`** compared to direct routing.
- With a nearby VPS (10–25 ms from both phone and home), expect an extra **15–45 ms RTT** on top of normal LTE/5G or home Wi-Fi latency.
- **Mobile data note:** The VPS relay adds **latency only** — it uses **zero extra mobile data** on your phone beyond normal WireGuard packet framing.

---

## 3. Setup Steps

### Step A — Provision the VPS Relay (`relay/`)

1. Copy `relay/` to your VPS and run the install script as root (or run `docker compose up -d --build` inside `relay/`):
   ```bash
   cd relay
   # Set HOMELINK_RELAY_ALLOW_SSH=true ONLY if managing the VPS over TCP/22!
   sudo HOMELINK_RELAY_ALLOW_SSH=true bash scripts/install-vps.sh
   ```
   > **Firewall rule:** By default `homelink-relay` locks public ingress on the WAN interface to **only UDP 51820 and UDP 51821** (link port). Set `"allow_ssh": true` (or `HOMELINK_RELAY_ALLOW_SSH=true`) if you access the VPS over SSH.
2. Print the VPS relay's public key:
   ```bash
   homelink-relay status
   ```
   Note the **`Relay Public Key`** and your VPS's **public IPv4 address**.

### Step B — Configure the Home Gateway (`gateway/` or `gateway-userspace/`)

1. Generate your home gateway's dedicated relay link key (`wg-relay.key` with `0600` perms):
   ```bash
   homelink-gateway relay-setup
   # Or for Termux userspace gateway:
   homelink-gateway-termux relay-setup
   ```
   Copy the printed **`Gateway Relay Public Key`**.
2. Edit `/etc/homelink/config.json` (or `~/.homelink/config.json` in Termux) to enable `relay`:
   ```json
   "relay": {
     "enabled": true,
     "relay_public_key": "<VPS_RELAY_PUBLIC_KEY>",
     "relay_endpoint": "<VPS_PUBLIC_IP>:51821",
     "link_ip": "10.77.0.2/32",
     "link_interface": "wg-relay",
     "public_wg_port": 51820
   }
   ```

### Step C — Authorize Home Gateway on VPS & Verify

1. On the **VPS**, register the home gateway's `wg-relay` public key (`10.77.0.2/32` only):
   ```bash
   homelink-relay add-gateway <GATEWAY_RELAY_PUBLIC_KEY>
   homelink-relay status
   ```
2. On the **home gateway**, verify `wg-relay` handshakes and DNAT path:
   ```bash
   homelink-gateway relay-setup
   homelink-gateway doctor
   ```
3. Start (or restart) `homelink-gateway serve`.
4. Pair your phone over **home Wi-Fi** (`homelink-gateway pair`). The pairing HTTPS call stays **LAN-only**; the returned WireGuard endpoint automatically points at `<VPS_PUBLIC_IP>:51820` (`is_relay: true`).

---

## 4. Security Notes

- **Zero plaintext exposure:** Inner WireGuard tunnels use keys stored exclusively in Android Keystore on the phone and `wg0.key` (`0600`) on the home gateway. The VPS cannot decrypt HTTP/DNS payloads, TLS handshakes, or inner `10.66.0.x` headers.
- **If the VPS is compromised:** An attacker with root on the VPS sees only outer WireGuard ciphertext, timing, packet sizes, your home WAN IP (connected to `wg-link`), and the phone's current public IP/port. They **cannot** impersonate a paired phone, forge WireGuard sessions, inject packets into `wg0`, or access your home LAN pairing API.
- **Key isolation:** The home gateway uses a separate X25519 identity (`wg-relay.key`) for the VPS link from its phone-facing `wg0.key`, and the VPS firewall drops all public ports except `51820/udp` and `51821/udp` (plus TCP/22 only if `allow_ssh: true`).

---

## 5. Android Diagnostics & Error Handling

- **Diagnostics → `Relay path`:** Explicitly shows `Endpoint is a relay: Yes (<host>:51820)` or `No (direct home endpoint)`.
- **`"Home gateway offline"` error:** If your phone can reach the VPS relay (`UDP/51821` link port responds without ICMP error) while the home gateway's WireGuard handshake fails, HomeLink distinguishes that from a phone/VPS outage and surfaces **`Home gateway offline`**.
