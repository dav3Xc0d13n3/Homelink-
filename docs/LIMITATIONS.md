# HomeLink Limitations & Test Coverage

## 1. Known Architectural Limitations

### CGNAT & Relay Support
- If your home ISP uses **Carrier-Grade NAT (CGNAT)** (`100.64.0.0/10`) or your cellular carrier blocks inbound UDP to home, direct WireGuard handshakes cannot reach your home router.
- **Implemented solution (`relay/` + `gateway/` Stage 8 + `gateway-userspace/` Stage 3b):** Deploy `homelink-relay` on any small public-IPv4 Linux VPS. The home gateway initiates an outbound `wg-relay` link (`PersistentKeepalive = 25`) to the VPS, and phones pair with the VPS public UDP `51820` endpoint while remaining end-to-end encrypted with the home gateway. See [RELAY.md](RELAY.md) and [TERMUX_GATEWAY.md](TERMUX_GATEWAY.md).
- ICMP echo (ping) packets are not forwarded as raw sockets by the rootless Termux userspace gateway (`gateway-userspace/`), because Android prohibits unprivileged ICMP raw sockets; TCP/HTTPS and UDP/DNS traffic forward normally.

### Gateway Subnet & IPv6 Support
- The Go gateway (`gateway/internal/store/store.go`) currently allocates **IPv4 `/32` peer addresses** from `wg_subnet` (default `10.66.0.0/24`, up to 252 concurrent peers) and configures IPv4 `iptables` NAT masquerading (`ip_forward=1`).
- The Android client sets `AllowedIPs = 0.0.0.0/0, ::/0` at MTU `1280` so IPv6 leaks are prevented if the device has an IPv6 link, though end-to-end IPv6 forwarding requires manual IPv6 setup on the gateway host.

### Admin `/status` Endpoint Authentication
- The gateway's `admin.token` is intentionally stored only on the gateway host (`/var/lib/homelink/admin.token`) and is **not** provisioned onto paired phones.
- Consequently, when Android Diagnostics probes `GET /status` over LAN or tunnel, receiving `HTTP 401` confirms the gateway TLS endpoint is reachable and responding, while full peer counts (`200 OK`) are viewed via `homelink-gateway devices` or authenticated `curl` on the gateway host.

### Android Wi-Fi SSID Detection
- Reading the active Wi-Fi SSID during Step 1 of pairing requires Android's `ACCESS_FINE_LOCATION` runtime permission and device Location services enabled (an Android OS privacy requirement). Without it, HomeLink still detects that you are on Wi-Fi and allows pairing, but displays `"Connected (Grant location permission to show SSID)"`.

---

## 2. What Was Tested vs. What Was Not Tested

### Tested in This Build Environment
- **Android Kotlin & Compose compilation (`compile_applet` / Gradle):** Verified debug and release Kotlin compilation, resources, manifest merging, and R8 configuration.
- **JVM & Robolectric unit tests (`gradle :app:testDebugUnitTest`):**
  - `ExampleRobolectricTest`: Verified `app_name` (`HomeLink`), `android:allowBackup="false"`, and disabled mock connect state.
  - `Stage5DiagnosticsTest`: Verified `DiagnosticsRunner` sequential logic (offline vs. unreachable vs. healthy checks via `FakeProbeBackend`), all error mappings, and `DiagnosticReportFormatter` redaction of public IPs, bearer tokens, fingerprints, and keys.
  - `Stage6LowDataTest`: Verified `TrafficAccountingCalculator` mobile/Wi-Fi separation, 60 B/packet encapsulation overhead math, day/month rollover, and `LowDataConnectConfig.toWireGuardRuntimePlan()` mapping.

### NOT Tested (No Physical Phone / Emulator / Live Kernel WG Host in Build Environment)
The container build environment has **no Android Emulator, no ADB, and no physical cellular/home router hardware**. The following **must be manually tested on a real Android phone and Linux gateway** before production reliance:

1. **Real WireGuard Kernel/GoBackend Tunnel on Android:** Approving `VpnService.prepare()`, bringing up `GoBackend` (`homelink0`), confirming a live WireGuard handshake against `homelink-gateway` on a Raspberry Pi / Linux host, and verifying `generate_204` through the tunnel.
2. **Real CameraX + ML Kit QR Scanning:** Pointing a physical phone camera at `homelink-gateway pair` terminal QR output and verifying TLS SPKI pin verification against the gateway's self-signed ECDSA certificate over home Wi-Fi.
3. **Wi-Fi ↔ Cellular Roaming & Reconnect:** Switching from home Wi-Fi to 4G/5G mid-session and verifying `NetworkCallback` triggers bounded roaming reconnects, Wi-Fi-only pause behavior, idle auto-disconnect, and screen-off pause/resume.
4. **Always-On & Lockdown VPN:** Enabling Android System VPN Settings → Always-On / Block connections without VPN and verifying `HomeLinkVpnService` startup and UI disablement guards.
5. **Gateway Docker / `systemd` Runtime on Target Hardware:** Running `homelink-gateway serve`, `pair`, `devices`, `revoke`, and `doctor` on an actual Linux `arm64`/`amd64` host with `iptables` NAT and router port forwarding (`51820/udp`).
6. **Release APK Runtime (`isMinifyEnabled = true`):** Installing a signed release APK on a device to verify R8 didn't strip any reflection/JNI paths in WireGuard `GoBackend`, CameraX, or ML Kit Barcode Scanning.
