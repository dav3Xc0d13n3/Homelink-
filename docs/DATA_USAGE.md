# HomeLink Data Usage & Accounting Explained

## 1. HomeLink Does Not Make Mobile Data Free

> **Routed traffic still uses your mobile data plan unless your carrier provides a zero-rated or authorised arrangement. HomeLink does not make mobile data free.**

Every byte your phone sends or receives through the WireGuard tunnel over cellular (5G/LTE) still travels across your mobile carrier's network to reach your home gateway. HomeLink never spoofs HTTP `Host` headers, TLS SNI values, or carrier billing headers.

---

## 2. Tunnel Data vs. Routed Data

HomeLink separates its data counters so you can see exactly how much data your apps use versus how much overhead the VPN connection itself generates:

| Counter | What Is Included |
| :--- | :--- |
| **Routed data** | Actual decrypted app payload bytes (`RX + TX`) delivered through the `homelink0` WireGuard interface while browsing, streaming, or syncing. |
| **Tunnel data** | WireGuard control traffic and HomeLink's own probes: Noise_IKpsk2 handshakes (~240 B each), persistent keepalive packets (60 B each), the single-per-connect `generate_204` verification check, and on-demand `/status` checks on Diagnostics. |
| **UDP / WireGuard framing (Estimated)** | Every routed packet gains roughly **60 bytes** of outer IPv4 (20 B) + UDP (8 B) + WireGuard header/MAC (32 B) encapsulation overhead on the carrier wire. |

Because Android's `VpnService` / WireGuard statistics report inner tunnel payload bytes (`totalRx` / `totalTx`), HomeLink labels cellular totals as **Mobile (Estimated)** and adds the framing estimate (`~60 B` per `1280 B` MTU packet) plus measured control bytes so the estimate reflects real carrier usage as closely as possible.

---

## 3. Session, Today, and This Month Breakdown

On the **Home** screen, switch between **Session**, **Today**, and **This Month** to inspect:
- **Mobile (Estimated):** `Routed + Tunnel + Estimated UDP/WG framing` transferred while on cellular.
- **Wi-Fi:** `Routed + Tunnel` transferred while on Wi-Fi (kept strictly separate from your cellular budget).

You can also configure a **Monthly mobile warning (MB)** in **Settings → Low Data Connect** to receive a local notification if estimated cellular tunnel usage crosses your chosen threshold.

---

## 4. Saving Background Data with Low Data Connect

Low Data Connect (enabled by default in **Settings**) minimizes background traffic without breaking WireGuard:

- **Zero idle polling:** No background status loops run when disconnected.
- **Once-per-connect internet check:** `generate_204` runs once during connection establishment instead of on a recurring timer.
- **Visible-only latency pings:** Gateway RTT pings run only when the **Home** or **Diagnostics** screen is in the foreground.
- **Event-driven reconnect:** Reconnections trigger only on Android `NetworkCallback` transitions (bounded by max retries and backoff cap), never on a blind loop.
- **Longer Keepalive (`120s` default / `Off` / `60s` / Custom):** Reduces background keepalive packets. Note that setting keepalive to **Off** or **>= 90s** may allow your carrier or router NAT mapping to expire while idle, causing incoming traffic from home to stall until your phone sends an outbound packet.
- **Optional Idle Auto-Disconnect & Screen-Off Pause:** Automatically tear down the tunnel when no traffic passes for *N* minutes or after the screen stays off for *N* minutes (both disabled by default).
- **Network Profiles:** Neutral presets (**Standard Plan / Wi-Fi**, **Zero-Rated Service**, **Employer / Enterprise APN**, **Wi-Fi Only Saver**) that only adjust display labels and keepalive/transport defaults.
