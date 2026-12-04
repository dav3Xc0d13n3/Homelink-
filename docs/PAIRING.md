# Pairing HomeLink With Your Home Gateway

This guide walks you through setting up your home network, starting the gateway, pairing your Android phone over home Wi-Fi, and revoking a lost device.

> **Important:** You must be **at home on your home Wi-Fi** when pairing a phone. The pairing API listens only on your private home LAN (`https://<lan-ip>:8443`) and is never exposed to the public internet.

---

## Step 1: Give Your Gateway Machine a Fixed Home IP

Your Raspberry Pi or mini PC needs the same local IP address every time it reboots so your router's port forward keeps working.

1. Log in to your home router's admin web page (commonly `http://192.168.1.1` or `http://192.168.0.1`).
2. Find **DHCP Reservation**, **Static Lease**, or **Address Reservation**.
3. Select your Raspberry Pi / mini PC and assign it a fixed LAN IP (for example, `192.168.1.50`).

---

## Step 2: Set Up Dynamic DNS (DDNS)

Most home internet providers change your home's public IP address occasionally. DDNS gives your home a permanent hostname (like `myhome.duckdns.org`) so your phone can always find it.

1. Create a free hostname with a DDNS provider (such as DuckDNS, No-IP, or your router's built-in DDNS service).
2. Configure your router or a tiny cron/container updater on your Pi to keep that hostname pointing to your current home IP.
3. Put that hostname into your gateway config:
   - **Docker Compose:** set `HOMELINK_PUBLIC_ENDPOINT: "myhome.duckdns.org"` in `gateway/docker-compose.yml` and run `docker compose up -d`.
   - **systemd:** set `"public_endpoint": "myhome.duckdns.org"` in `/etc/homelink/config.json` and run `sudo systemctl restart homelink-gateway`.

*(If you have a static public IPv4 address from your ISP, you can put that IP in `public_endpoint` instead of a DDNS hostname.)*

---

## Step 3: Forward Only the WireGuard UDP Port on Your Router

You do **not** need custom router firmware like OpenWrt. Just add one port-forwarding rule:

1. In your router admin page, open **Port Forwarding** (sometimes called **Virtual Server** or **NAT Gaming**).
2. Create a single rule:
   - **Protocol:** `UDP` (not TCP)
   - **External / Public Port:** `51820`
   - **Internal / LAN IP:** your gateway's reserved IP (e.g., `192.168.1.50`)
   - **Internal Port:** `51820`
3. Save and apply.

> **Security Warning:** Do **NOT** port-forward port `8443` (TCP). Port `8443` is the LAN-only pairing and admin API. Only `51820/udp` should face the internet.

Run `doctor` on the gateway to double-check forwarding, NAT, DDNS, and whether your ISP uses CGNAT:
```bash
# Docker:
docker exec -it homelink-gateway homelink-gateway doctor

# systemd:
sudo homelink-gateway doctor
```

---

## Step 4: Generate a Pairing QR Code & 6-Digit Code

On your home server / Raspberry Pi terminal, run:
```bash
# Docker:
docker exec -it homelink-gateway homelink-gateway pair

# systemd:
sudo homelink-gateway pair
```
The gateway prints:
- A scannable terminal **QR code** (containing `gateway_url`, single-use `token`, TLS certificate `gateway_public_key_fingerprint`, and `expiry`)
- A **6-digit code** (single-use, expires in **5 minutes**)
- The **Gateway URL** (e.g., `https://192.168.1.50:8443`) and **SPKI Fingerprint** (`sha256/...`)

---

## Step 5: Pair From the HomeLink Android App

1. Connect your Android phone to your **home Wi-Fi** (turn off cellular-only mode or other VPNs).
2. Open **HomeLink** and go to the **Pair** tab.
3. **Step 1 (Wi-Fi Check):** Confirm the app shows **On Wi-Fi**. (Optionally grant Location permission if you want the app to verify and display your Wi-Fi SSID; Android requires Location permission to read Wi-Fi SSIDs.) Tap **Continue**.
4. **Step 2 (Scan QR or Enter Code):**
   - **Recommended (QR Scan):** Grant Camera permission and point the scanner at the terminal QR code. HomeLink automatically extracts the gateway URL, one-time token, and pinned TLS certificate fingerprint.
   - **Manual 6-Digit Fallback:** Switch to the **6-Digit Code** tab, enter the Gateway URL (`https://192.168.1.50:8443`), the 6-digit code, and the `sha256/...` fingerprint printed by `homelink-gateway pair`, then tap **Pair Device**.
5. **Steps 3–5:** HomeLink pins the gateway's TLS certificate fingerprint, sends your device ID, editable device name, and WireGuard public key to `POST /pair`, encrypts the returned gateway config with Android Keystore, and displays the paired gateway summary.
6. Go to the **Home** tab and tap **Connect** (approve Android's VPN permission dialog on first connect).

---

## Step 6: Viewing Paired Devices & Revoking Access

### List Paired Devices on the Gateway
```bash
# Docker:
docker exec -it homelink-gateway homelink-gateway devices

# systemd:
sudo homelink-gateway devices
```

### Revoke a Lost or Unused Phone
Revoking removes the phone's WireGuard peer immediately from `wg0` and marks it revoked in `peers.json`:
```bash
# Docker:
docker exec -it homelink-gateway homelink-gateway revoke <device_id>

# systemd:
sudo homelink-gateway revoke <device_id>
```
Alternatively, on the phone itself, open **Settings → Unpair this device** to wipe the local WireGuard keypair and gateway configuration from Android Keystore. (If the phone was stolen or wiped first, always run `homelink-gateway revoke <device_id>` on the gateway as well.)
