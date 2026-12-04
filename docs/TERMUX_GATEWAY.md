# HomeLink Termux Userspace Gateway Guide (`docs/TERMUX_GATEWAY.md`)

Run a **HomeLink home gateway on a spare Android phone** left plugged in at home using **Termux** (`gateway-userspace/`):
- **No root required**
- **No `/dev/net/tun` required**
- **No `iptables` or `net.ipv4.ip_forward` required**
- **Zero duplicated pairing code:** Shares `/pair`, single-use 6-digit tokens, AES/TLS pinning, device store, revocation, and session expiry directly from `gateway/`.

Because an unprivileged Termux process cannot create kernel TUN interfaces, `gateway-userspace` runs `golang.zx2c4.com/wireguard` + gVisor `netstack` in userspace and opens normal outbound OS TCP/UDP sockets from Termux for each peer flow, with per-peer connection limits, peer isolation, and idle timeouts.

---

## 1. Install Required Termux Packages

Install **Termux** from F-Droid or GitHub Releases (Play Store Termux builds are outdated), then run inside Termux:

```bash
pkg update && pkg upgrade -y
pkg install -y golang git tmux termux-api
```

---

## 2. Build `homelink-gateway-termux` (`GOOS=android/arm64`)

Clone or copy the repository into Termux and build directly on the phone (Go 1.23+):

```bash
cd ~/homelink/gateway-userspace
go mod tidy
CGO_ENABLED=0 GOOS=android GOARCH=arm64 go build -trimpath -ldflags="-s -w" \
  -o "$HOME/.local/bin/homelink-gateway-termux" ./cmd/homelink-gateway-termux
```

*(Note: Ensure `$HOME/.local/bin` is on your `PATH`, e.g. `export PATH="$HOME/.local/bin:$PATH"` in `~/.bashrc`.)*

---

## 3. Configure & Pair

1. Copy the Termux config template:
   ```bash
   mkdir -p ~/.homelink
   cp ~/homelink/gateway-userspace/config.example.json ~/.homelink/config.json
   ```
2. **If the home spare phone is behind mobile CGNAT / home NAT** (recommended for a phone left at home):
   - Run `homelink-gateway-termux relay-setup` to generate `wg-relay.key` (`0600`) and print your **Gateway Relay Public Key**.
   - Follow [docs/RELAY.md](RELAY.md) to register that key on your VPS (`homelink-relay add-gateway <KEY>`), then fill in `"relay_public_key"` and `"relay_endpoint"` in `~/.homelink/config.json`.
   - When `relay.enabled = true`, `gateway-userspace` opens the outbound `wg-relay` tunnel completely in userspace (`netstack`) with `PersistentKeepalive = 25` and forwards DNATed `UDP/51820` traffic into the local `wg0` engine.
3. Start the gateway inside `tmux` with wake-lock held:
   ```bash
   termux-wake-lock
   tmux new -s homelink 'homelink-gateway-termux serve --max-flows-per-peer 128'
   ```
4. Detach cleanly from `tmux` with **`Ctrl-b` then `d`**.
5. Pair your daily-carry phone while both phones are on home Wi-Fi:
   ```bash
   homelink-gateway-termux pair
   ```

---

## 4. Keep Android From Killing Termux in the Background

On the spare Android phone acting as your home gateway:

1. **Battery Optimization:** Open **Android Settings → Apps → Termux → Battery** and set it to **Unrestricted** (and repeat for **Termux:Boot** if installed).
2. **Acquire Wake Lock:** Always run `termux-wake-lock` before starting `homelink-gateway-termux serve` so Android Doze does not suspend CPU or sockets.
3. **Disable Android Wi-Fi Sleep / Data Saver:** Ensure Wi-Fi stays on while charging/sleeping and Background Data is unrestricted.
4. **Phantom Process Killer (Android 12+):** If Android kills long-running child processes after 24h on heavy load, enable Developer Options → *"Disable child process restrictions"* (or keep active flows bounded with `--max-flows-per-peer 128`).

---

## 5. Auto-Start on Reboot (`Termux:Boot`)

1. Install the **Termux:Boot** add-on (same F-Droid/GitHub source & signing key as Termux) and open it once so Android registers boot permission.
2. Disable battery optimization for **Termux:Boot** as well.
3. Copy the boot script:
   ```bash
   mkdir -p ~/.termux/boot
   cp ~/homelink/gateway-userspace/scripts/termux-boot-start.sh ~/.termux/boot/homelink-start.sh
   chmod +x ~/.termux/boot/homelink-start.sh
   ```

---

## 6. Resource Limits & Peer Isolation

- **Per-peer flow cap:** Default `128` concurrent TCP/UDP flows per paired peer (`--max-flows-per-peer`) prevents one device from exhausting Android's `1024`–`4096` file descriptor limit (`RLIMIT_NOFILE`).
- **Idle timeouts:** TCP flows expire after `5m` idle, UDP after `90s`, DNS queries after `30s`.
- **Peer isolation:** Source IP of every forwarded packet is verified against active paired peers; lateral peer-to-peer subnet traffic (`10.66.0.x <-> 10.66.0.y`) is dropped; revoking a device immediately cancels all its active flows.

---

## 7. What Was NOT Tested on a Real Device

The Android build container where this repository was authored **does not have a Go toolchain (`go`), Termux runtime, Linux VPS, or physical Android hardware**. Consequently:
- **`relay/` (`homelink-relay`) and `gateway-userspace/` (`homelink-gateway-termux`):** Code and unit tests (`router_test.go`, `relay_test.go`, `server_test.go`) were written cleanly without live `go test ./...` or `GOOS=android/arm64 go build` execution in the container. You **must** run `go test ./...` on your Linux/Termux machine first.
- **Live Termux runtime & Android Doze survival:** Running `termux-wake-lock`, `Termux:Boot`, and sustained WireGuard `netstack` forwarding through CGNAT VPS relay have **not** been tested on a physical Android phone.
- **Live ICMP/DNS/UDP edge cases in userspace `netstack`:** Ping (ICMP echo) from phones through `netstack` TCP/UDP forwarders does not open raw ICMP sockets without root; connectivity checks (`https://connectivitycheck.gstatic.com/generate_204`) use TCP/HTTPS + UDP/DNS which work without root.
