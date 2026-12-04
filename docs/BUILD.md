# Building HomeLink

This guide covers building the **HomeLink Android client** and building/running the **HomeLink Go WireGuard Gateway** (`gateway/`).

---

## 1. Required Versions

### Android Client
| Component | Version |
| :--- | :--- |
| JDK | **Java 17** (configured via `compileOptions` `VERSION_17`) |
| Gradle | **9.3.1** (see `gradle/wrapper/gradle-wrapper.properties`) |
| Android Gradle Plugin (AGP) | **9.1.1** |
| Kotlin / Compose Compiler | **2.4.21** |
| Android `compileSdk` / `targetSdk` | **36** |
| Android `minSdk` | **26** (Android 8.0 Oreo) |
| WireGuard Tunnel Library | `com.wireguard.android:tunnel:1.0.20260102` |
| CameraX / ML Kit Barcode | `1.5.0` / `17.3.0` |
| OkHttp | `4.10.0` |

### Home Gateway (`gateway/`)
| Component | Version / Target |
| :--- | :--- |
| Go | **1.23+** |
| Target OS / Arch | Linux on Raspberry Pi / mini PC (`linux/arm64`, `linux/amd64`) |
| Container Base Image | `golang:1.23-alpine` (builder), `alpine:3.21` (runtime) |
| Runtime System Tools | `wireguard-tools`, `wireguard-go` (userspace fallback), `iproute2`, `iptables`, `ca-certificates` |
| Optional Router OS | Router firmware flashing is **not** required; OpenWrt is optional if you cross-compile `homelink-gateway` for your router architecture |

---

## 2. Android Build Steps

All Gradle commands are run from the repository root.

> **Note:** In environments where the Gradle wrapper (`./gradlew`) is omitted, invoke `gradle` directly using your installed Gradle 9.3.1+ binary. Locally in Android Studio or standard checkouts, `./gradlew` can be used if present.

### Build the Debug APK
```bash
gradle :app:assembleDebug
```
**Output path:**
```text
app/build/outputs/apk/debug/app-debug.apk
```

### Run Local Unit & Robolectric Tests
```bash
gradle :app:testDebugUnitTest
```
This runs:
- `ExampleUnitTest`
- `ExampleRobolectricTest` (verifies `app_name`, `android:allowBackup="false"`, and disabled mock connection state)
- `Stage5DiagnosticsTest` (verifies diagnostic runner checks, error mapping, and report redaction)
- `Stage6LowDataTest` (verifies tunnel vs routed data accounting, encapsulation overhead, and Low Data Connect config mapping)

### Build the Release APK / Bundle (R8 Minified)
Release builds enable R8 code shrinking, obfuscation, and resource shrinking (`isMinifyEnabled = true`, `isShrinkResources = true` in `app/build.gradle.kts` with keep rules in `app/proguard-rules.pro`).

Provide your upload keystore environment variables before building release artifacts:
```bash
export KEYSTORE_PATH=/path/to/my-upload-key.jks
export STORE_PASSWORD='your-store-password'
export KEY_PASSWORD='your-key-password'

gradle :app:assembleRelease
# Or Android App Bundle:
gradle :app:bundleRelease
```
**Release output paths:**
- APK: `app/build/outputs/apk/release/app-release.apk`
- AAB: `app/build/outputs/bundle/release/app-release.aab`

---

## 3. Home Gateway Build & Run (`gateway/`)

### Option A: Docker Compose (Recommended)
1. Change into the `gateway/` directory:
   ```bash
   cd gateway
   ```
2. Edit `docker-compose.yml` and set `HOMELINK_PUBLIC_ENDPOINT` to your DDNS hostname (e.g., `myhome.duckdns.org`) or static public IPv4 address.
3. Build and start the container:
   ```bash
   docker compose up -d --build
   ```
4. Verify gateway health and CGNAT/routing checks:
   ```bash
   docker exec -it homelink-gateway homelink-gateway doctor
   ```

### Option B: Multi-Arch Docker Build (`arm64` + `amd64`)
```bash
cd gateway
docker buildx build --platform linux/arm64,linux/amd64 -t homelink-gateway:latest .

docker run -d \
  --name homelink-gateway \
  --restart unless-stopped \
  --network host \
  --cap-add NET_ADMIN \
  --cap-add SYS_MODULE \
  --device /dev/net/tun:/dev/net/tun \
  --sysctl net.ipv4.ip_forward=1 \
  -e HOMELINK_PUBLIC_ENDPOINT="myhome.duckdns.org" \
  -v homelink_data:/var/lib/homelink \
  homelink-gateway:latest
```

### Option C: Plain Linux `systemd` Install (No Docker)
1. Ensure Go 1.23+ is installed on your Raspberry Pi or mini PC.
2. Run the installer as root:
   ```bash
   cd gateway
   sudo chmod +x scripts/install-systemd.sh
   sudo ./scripts/install-systemd.sh
   ```
   The script installs `wireguard-tools`, `iproute2`, and `iptables`, builds `/usr/local/bin/homelink-gateway` (`CGO_ENABLED=0`), initializes `/etc/homelink/config.json` and `/var/lib/homelink` (`0700`), enables `net.ipv4.ip_forward=1`, and enables `homelink-gateway.service`.
3. Edit `/etc/homelink/config.json` and set `"public_endpoint"` to your DDNS hostname or static public IP.
4. Restart and verify:
   ```bash
   sudo systemctl restart homelink-gateway
   sudo homelink-gateway doctor
   ```

### Option D: Running Gateway Unit Tests
```bash
cd gateway
go test ./...
```
