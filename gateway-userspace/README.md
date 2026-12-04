# HomeLink Userspace Gateway for Termux (`gateway-userspace/`)

Rootless WireGuard home gateway for Android phones running inside **Termux** (`GOOS=android/arm64`), requiring **no root**, **no `/dev/net/tun`**, **no `iptables`**, and **no `ip_forward`**.

- Shares pairing API, 6-digit single-use tokens, device store, revocation, session expiry, and X25519/TLS key management directly from `../gateway` (`replace github.com/homelink/gateway => ../gateway`).
- Terminates WireGuard peers in userspace with `golang.zx2c4.com/wireguard` + gVisor `netstack`.
- Forwards each peer TCP and UDP flow via unprivileged OS sockets with per-peer connection limits (`--max-flows-per-peer`), idle timeouts, peer isolation, and port 53 DNS resolution.
- Supports Stage 8 VPS relay mode (`wg-relay` over `netstack` with `PersistentKeepalive = 25`), bypassing both router port-forwarding and mobile ISP CGNAT.

See [docs/TERMUX_GATEWAY.md](../docs/TERMUX_GATEWAY.md) for full Termux setup, wake-lock, battery exemption, and `Termux:Boot` instructions.
