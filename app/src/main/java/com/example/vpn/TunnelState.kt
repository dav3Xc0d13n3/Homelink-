package com.example.vpn

enum class TunnelConnectionState {
  IDLE,
  CHECKING_GATEWAY,
  HANDSHAKING,
  VERIFYING_INTERNET,
  CONNECTED,
  ERROR,
}

/**
 * Canonical error mapping shared across Stage 4 VPN tunnel state machine,
 * Home screen error card, and Stage 5 DiagnosticsRunner.
 */
enum class TunnelError(
  val title: String,
  val likelyCause: String,
  val suggestedFix: String,
) {
  HOME_ROUTER_OFFLINE(
    title = "Home router offline",
    likelyCause = "Your home router or Raspberry Pi / mini PC gateway is powered off or disconnected from the home LAN.",
    suggestedFix = "Verify power and Ethernet link at home, and confirm the homelink-gateway container or systemd service is running.",
  ),
  HOME_GATEWAY_OFFLINE(
    title = "Home gateway offline",
    likelyCause = "The VPS relay is reachable, but your home gateway's outbound wg-relay link is down or unreachable.",
    suggestedFix = "Check power and internet access at home, and run 'homelink-gateway doctor' or 'homelink-gateway relay-setup' on your home gateway.",
  ),
  GATEWAY_UNREACHABLE(
    title = "Gateway unreachable",
    likelyCause = "Your phone has internet access, but the home endpoint could not be resolved or reached over UDP/HTTPS.",
    suggestedFix = "Verify your DDNS hostname resolves to your home IP, confirm UDP port 51820 is forwarded on your router, or check for ISP CGNAT.",
  ),
  INVALID_PAIRING(
    title = "Invalid pairing",
    likelyCause = "No valid paired gateway config was found, or the pairing token/configuration is corrupted or expired.",
    suggestedFix = "Open the Pair tab while on your home Wi-Fi and scan a fresh single-use QR code or 6-digit token from the gateway.",
  ),
  AUTH_FAILED(
    title = "Authentication failure",
    likelyCause = "This device's WireGuard keypair or peer registration was rejected, revoked, or expired on the home gateway.",
    suggestedFix = "Check session expiry in Settings, verify this device is not revoked on the gateway, and re-pair if needed.",
  ),
  NO_NETWORK(
    title = "No mobile data connectivity",
    likelyCause = "Neither cellular data nor Wi-Fi uplink is currently available on this phone.",
    suggestedFix = "Enable mobile data or connect to a Wi-Fi network, then tap Connect or re-run Diagnostics.",
  ),
  CARRIER_BLOCKED(
    title = "Carrier blocks the connection",
    likelyCause = "Your mobile carrier or restrictive Wi-Fi firewall appears to drop WireGuard UDP packets while normal HTTPS works.",
    suggestedFix = "Try switching to another network (e.g. Wi-Fi or alternate carrier), change the gateway UDP port, or use a TCP/relay fallback if configured.",
  ),
  TUNNEL_TIMEOUT(
    title = "Tunnel connection timeout",
    likelyCause = "The WireGuard handshake or post-handshake verification did not respond within the timeout window.",
    suggestedFix = "Confirm your home router UDP forward and gateway firewall rules, or open Diagnostics to pinpoint where the path stalled.",
  ),
  INTERNET_CHECK_FAILED(
    title = "Internet verification failed",
    likelyCause = "WireGuard handshake succeeded, but outbound HTTPS traffic through the home gateway failed.",
    suggestedFix = "Tunnel was torn down. On the home gateway, verify net.ipv4.ip_forward=1, iptables NAT masquerade, and WAN internet access.",
  ),
  VPN_PERMISSION_DENIED(
    title = "VPN permission required",
    likelyCause = "Android VPN permission was declined or cancelled by the user.",
    suggestedFix = "Tap Connect again and approve Android's VPN connection request.",
  ),
  VPN_REVOKED(
    title = "VPN disconnected by system",
    likelyCause = "Another VPN app started or Android revoked HomeLink's active VPN interface.",
    suggestedFix = "Tap Connect to re-establish your WireGuard tunnel.",
  );

  val message: String get() = likelyCause
  val guidance: String get() = suggestedFix
}

data class TunnelTelemetrySnapshot(
  val state: TunnelConnectionState = TunnelConnectionState.IDLE,
  val error: TunnelError? = null,
  val errorDetail: String? = null,
  val durationSeconds: Long = 0L,
  val rxBytes: Long = 0L,
  val txBytes: Long = 0L,
  val overheadBytes: Long = 0L,
  val rxSpeedMbps: Double = 0.0,
  val txSpeedMbps: Double = 0.0,
  val lastHandshakeAgeSeconds: Long? = null,
  val latencyMs: Long? = null,
  val latencyHistoryMs: List<Long> = emptyList(),
  val networkType: String = "Checking…",
  val isAlwaysOn: Boolean = false,
  val isLockdownEnabled: Boolean = false,
  val reconnectAttempt: Int = 0,
  val keepaliveSeconds: Int = 120,
  val reconnectOnNetworkChangeOnly: Boolean = true,
  val isPausedForScreenOff: Boolean = false,
  val statusNote: String? = null,
) {
  val routedBytes: Long
    get() = (rxBytes + txBytes).coerceAtLeast(0L)
}
