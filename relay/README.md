# HomeLink CGNAT VPS Relay (`relay/`)

Minimal stateless WireGuard UDP forwarder for homes behind ISP CGNAT (LTE/5G home internet, Starlink, DS-Lite, or locked ISP routers).

- **Blind forwarding:** Phone WireGuard traffic remains end-to-end encrypted with the home gateway (`wg0`). The VPS never holds phone keys or sees plaintext IP packets.
- **Public ports:** Only UDP `51820` (phone WireGuard endpoint) and UDP `51821` (site-to-site `wg-link` to home gateway) are permitted publicly.
- **Link subnet:** `wg-link` binds `10.77.0.1/24` with a single peer (`10.77.0.2/32` for the home gateway). Inbound UDP `51820` is DNATed to `10.77.0.2:51820` and `MASQUERADE`d onto `wg-link` so gateway replies always return through the VPS link.

## Quick Start

```bash
cd relay
sudo bash scripts/install-vps.sh
```

Or run via Docker Compose:

```bash
cd relay
docker compose up -d --build
docker compose exec homelink-relay homelink-relay status
```

Register your home gateway's relay link public key (printed by `homelink-gateway relay-setup`):

```bash
homelink-relay add-gateway <GATEWAY_WG_RELAY_PUBLIC_KEY>
homelink-relay status
```
