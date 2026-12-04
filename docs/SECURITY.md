# HomeLink Security Architecture & Threat Model

HomeLink is a self-hosted WireGuard VPN tunnel between your Android phone and a Linux gateway on your home network. There is no third-party cloud server or commercial VPN middleman.

---

## 1. Threat Model & Trust Boundaries

| Trust Zone | What Happens Here | Security Mechanism |
| :--- | :--- | :--- |
| **Android Phone** | Generates WireGuard X25519 keypair, stores keys & config, manages `VpnService` | `KeystoreSecureVault` encrypts private key and paired gateway config via AES-256-GCM in `AndroidKeyStore`; `android:allowBackup="false"` and explicit backup/D2D exclusions |
| **Home Wi-Fi LAN (Pairing)** | Phone exchanges public key + one-time token with gateway over HTTPS | Gateway binds API strictly to a private LAN IP (`ResolveLANBindIP` rejects `0.0.0.0` and public IPs); TLS 1.3 self-signed cert pinned via QR SPKI SHA-256 |
| **Untrusted Networks (Cellular / Public Wi-Fi)** | Phone tunnels all IP traffic (`0.0.0.0/0, ::/0`) to home router UDP port | Official WireGuard protocol (`com.wireguard.android:tunnel`); Curve25519 + ChaCha20-Poly1305 + BLAKE2s |
| **Home Gateway Host** | Terminates `wg0`, enforces peer isolation, NATs traffic out home WAN | Root/0700 `/var/lib/homelink`, `0600` private keys & tokens, per-peer `AllowedIPs = <tunnel_ip>/32`, 60s expiry reaper |

---

## 2. Cryptographic Key Storage

### On Android (`KeystoreSecureVault.kt`)
- **On-Device Key Generation:** WireGuard Curve25519 keys are generated locally using `com.wireguard.crypto.KeyPair()`. There is no manual config import and private keys never leave the device.
- **Keystore Wrapping:** A hardware-backed (where supported) 256-bit AES-GCM master key (`homelink_keystore_master_v1`) is created in `AndroidKeyStore`.
- **Encrypted Persistence:** Both the WireGuard private key (`wg_private_key_enc`) and paired gateway parameters (`paired_gateway_enc`) are AES-GCM encrypted with randomized IVs before storage in `homelink_secure_vault` DataStore.
- **No Plaintext Logging or Backups:** No `Log.*` or `println` calls exist in app source; `DiagnosticReportFormatter` strips bearer tokens, fingerprints, base64 keys, and full public IPs. `AndroidManifest.xml` sets `android:allowBackup="false"`, and both `backup_rules.xml` and `data_extraction_rules.xml` explicitly exclude the vault DataStore and VPN prefs from cloud backup and device-to-device transfers.

### On the Home Gateway (`gateway/internal/crypto/keys.go`)
- **WireGuard Keypair (`wg0.key` / `wg0.pub`):** Generated via `crypto/ecdh` X25519 CSPRNG on first run inside `/var/lib/homelink` (`0700`). `wg0.key` is written atomically with `0600` permissions, never printed to logs, and loaded via `wg set wg0 private-key <path>` so it never appears in process command-line arguments.
- **Admin Bearer Token (`admin.token`):** 256-bit random hex secret written with `0600` permissions; verified using `subtle.ConstantTimeCompare`.

---

## 3. Self-Signed TLS & Certificate Pinning

Because the pairing API runs on a private home LAN IP (where public Let's Encrypt CA certificates are not practical), the gateway generates an ECDSA P-256 self-signed certificate (`tls.crt` / `tls.key`, TLS 1.3 minimum) on first run and computes its **SPKI SHA-256 fingerprint** (`sha256/<base64>`).

- **QR Pinning:** `homelink-gateway pair` embeds `gateway_public_key_fingerprint` in the QR payload.
- **Verification (`FingerprintTlsClientFactory.kt`):** Before sending `POST /pair`, Android installs a custom `X509TrustManager` and `HostnameVerifier` that checks certificate validity dates and requires an exact constant-time (`MessageDigest.isEqual`) match on the leaf certificate or SPKI SHA-256 digest. If the certificate does not match, pairing aborts immediately with `CertificateMismatch`—protecting against rogue LAN MITM proxies.

---

## 4. Pairing Token Design & Brute-Force Protection

- **Single-Use 6-Digit CSPRNG Tokens:** Generated via `crypto/rand`, stored in `tokens.json` (`0600`) **only as SHA-256 hashes** (`hashToken`), and checked in constant time under an exclusive `flock` file lock.
- **Short Expiry:** Default TTL is **5 minutes** (`pairing_ttl_seconds: 300`). Tokens are marked `used: true` atomically upon first consumption; replays return HTTP `410 Gone`.
- **Rate Limiting & Lockout (`ratelimit.go`):** All API routes enforce a token-bucket rate limit (20 req/min, burst 10). Repeated invalid tokens (5 bad attempts from an IP, or 15 globally) trigger a **15-minute lockout** (`HTTP 429` with `Retry-After`).

---

## 5. LAN-Only Admin API & Peer Lifecycle

- **Strict LAN Binding (`ResolveLANBindIP`):** The gateway refuses to bind the HTTPS API (`8443/tcp`) to `0.0.0.0` or any public IPv4 address. Only `51820/udp` (WireGuard) should be forwarded on your router.
- **Authenticated Admin Endpoints:** `GET /status` and `DELETE /devices/{id}` require `Authorization: Bearer <admin_token>`. The bearer token stays on the gateway host and is **not** stored on paired phones.
- **Session Expiry:** Each paired peer receives an expiration timestamp (`session_days`, default `30` days). A background reaper runs every **60 seconds** (`reconcilePeers`) to purge expired peers from `wg0`.
- **Immediate Revocation:** Running `homelink-gateway revoke <device_id>` (or `DELETE /devices/{id}`) marks the device revoked in `peers.json` and calls `wg set wg0 peer <pubkey> remove` immediately.

---

## 6. What Is NOT Protected

HomeLink protects traffic **between your phone and your home gateway** across untrusted cellular/Wi-Fi networks. It does **not** protect against:

1. **Your Home ISP or Upstream Internet:** Traffic leaves your home router toward the public internet normally. Websites and your home ISP see your home public IP and unencrypted metadata (or TLS SNI/DNS queries) just as if you were browsing on home Wi-Fi.
2. **A Compromised Home Gateway or Home LAN:** Once packets are decrypted at `wg0` on your Raspberry Pi / mini PC, that host can observe or route traffic. Keep your gateway OS patched and restrict SSH/root access.
3. **Device Compromise / Unlocked Phone:** Anyone with unlocked physical access to your phone or root access while the Keystore key is usable can use the active VPN tunnel or inspect app storage inside the unlocked user session.
4. **Traffic Analysis & Timing:** Observers on cellular or public Wi-Fi cannot read WireGuard payloads, but can still see packet timing, approximate sizes, and that your phone is communicating with your home IP on UDP port `51820`.
5. **Data Plan Billing:** Encrypting and tunneling traffic does not hide byte volume from your mobile carrier (see `DATA_USAGE.md`).
