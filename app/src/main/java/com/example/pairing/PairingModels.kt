package com.example.pairing

data class DeviceIdentity(
  val deviceId: String,
  val deviceName: String,
  val publicKeyBase64: String,
  val hasPrivateKey: Boolean,
)

data class QrPairingPayload(
  val gatewayUrl: String,
  val token: String,
  val gatewayFingerprint: String,
  val expiryEpochMillis: Long?,
)

data class PairedGatewayConfig(
  val gatewayName: String,
  val gatewayUrl: String,
  val gatewayPublicKey: String,
  val gatewayFingerprint: String,
  val endpoint: String,
  val tunnelIp: String,
  val dnsServers: List<String>,
  val sessionExpiresAtIso: String,
  val pairedAtEpochMillis: Long,
  val isRelayEndpoint: Boolean = false,
  val relayLinkPort: Int? = null,
)

sealed class PairingError(
  val title: String,
  val message: String,
  val guidance: String,
) {
  data class NotOnHomeWifi(val currentTransport: String) : PairingError(
    title = "Not on Home Wi-Fi",
    message = "Detected $currentTransport instead of your home Wi-Fi network.",
    guidance = "Pairing exchanges your WireGuard public key directly over your home LAN so the gateway can verify physical proximity. Connect to your home Wi-Fi and retry.",
  )

  data object ExpiredOrUsedCode : PairingError(
    title = "Code Expired or Already Used",
    message = "This single-use pairing token has expired (5-minute limit) or was already claimed.",
    guidance = "Generate a fresh QR code or 6-digit token on your home gateway and scan again.",
  )

  data class InvalidPairing(val detail: String) : PairingError(
    title = "Invalid Pairing Payload",
    message = detail,
    guidance = "Make sure you scanned a HomeLink gateway QR code using https:// and valid JSON fields.",
  )

  data class GatewayUnreachable(val endpoint: String) : PairingError(
    title = "Gateway Unreachable",
    message = "Could not reach $endpoint over HTTPS.",
    guidance = "Confirm your home gateway container is running, your phone is on the same home Wi-Fi subnet, and the port matches.",
  )

  data object CertificateMismatch : PairingError(
    title = "Certificate Fingerprint Mismatch",
    message = "The gateway TLS certificate does not match the pinned fingerprint from your QR code.",
    guidance = "Connection aborted before sending keys or tokens. Re-scan the latest QR code directly from your gateway.",
  )
}

data class PairingAttempt(
  val gatewayUrl: String,
  val token: String,
  val gatewayFingerprint: String?,
  val deviceId: String,
  val deviceName: String,
  val devicePublicKey: String,
)

sealed class PairingResult {
  data class Success(val config: PairedGatewayConfig) : PairingResult()
  data class Failure(val error: PairingError) : PairingResult()
}
