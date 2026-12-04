package com.example.ui.preview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class TunnelPreviewState {
  Disconnected,
  Handshaking,
  VerifyingInternet,
  Connected,
  Error,
}

enum class RoutingMode(val label: String) {
  DirectUdp("Direct UDP"),
  NatHolePunch("NAT Hole-Punch"),
  UserRelay("User Relay"),
  CgnatBlocked("CGNAT Blocked"),
  None("None"),
}

enum class DiagnosticStatus {
  Passed,
  Active,
  Pending,
  Failed,
}

enum class PreviewErrorType(
  val title: String,
  val summary: String,
  val remediation: String,
) {
  RouterOffline(
    title = "Router Offline",
    summary = "Your home router or gateway container is not responding to coordination heartbeats.",
    remediation = "Verify home power, Ethernet link to your Raspberry Pi / mini PC, and that the HomeLink gateway container is running.",
  ),
  GatewayUnreachable(
    title = "Gateway Unreachable",
    summary = "Direct UDP packets to your home endpoint and NAT hole-punching both timed out.",
    remediation = "Confirm UDP port forwarding or check if your home ISP uses CGNAT. If behind symmetric CGNAT, enable an optional relay.",
  ),
  InvalidPairing(
    title = "Invalid Pairing",
    summary = "The 6-digit pairing code or QR token is expired (5 min TTL), malformed, or already consumed.",
    remediation = "Generate a fresh single-use QR or 6-digit pairing code on your home gateway and scan again.",
  ),
  AuthFailure(
    title = "Auth Failure",
    summary = "The home gateway rejected this device's Curve25519 public key or the session expired.",
    remediation = "Revoke this device slot in the Pairing Wizard and complete a fresh key exchange.",
  ),
  NoMobileData(
    title = "No Mobile Data",
    summary = "No active cellular or Wi-Fi uplink is available on this phone.",
    remediation = "Enable mobile data or connect to Wi-Fi before starting the WireGuard tunnel.",
  ),
  CarrierBlock(
    title = "Carrier Block",
    summary = "The current cellular or captive Wi-Fi network appears to drop WireGuard UDP traffic.",
    remediation = "Switch to an alternate UDP port on your gateway or route via your self-hosted relay endpoint.",
  ),
  Timeout(
    title = "Timeout",
    summary = "WireGuard handshake succeeded or stalled, but internet verification through the home tunnel timed out.",
    remediation = "Check home WAN uplink and DNS forwarding inside the gateway container, then retry.",
  ),
}

enum class PreviewScenario(val label: String, val errorType: PreviewErrorType?) {
  Healthy("Healthy", null),
  RouterOffline("Router Offline", PreviewErrorType.RouterOffline),
  GatewayUnreachable("Gateway Unreachable", PreviewErrorType.GatewayUnreachable),
  InvalidPairing("Invalid Pairing", PreviewErrorType.InvalidPairing),
  AuthFailure("Auth Failure", PreviewErrorType.AuthFailure),
  NoMobileData("No Mobile Data", PreviewErrorType.NoMobileData),
  CarrierBlock("Carrier Block", PreviewErrorType.CarrierBlock),
  Timeout("Timeout", PreviewErrorType.Timeout),
}

enum class PairingStep {
  Capture,
  KeyExchange,
  Paired,
}

enum class PairingMethod {
  QrCode,
  SixDigitCode,
}

data class MockGatewayInfo(
  val isPaired: Boolean = true,
  val gatewayName: String = "Home-Pi4-GW",
  val routerStatusLabel: String = "Online · Last seen 3s ago",
  val endpoint: String = "home-gw.example.net:51820",
  val tunnelIp: String = "10.8.0.2/32",
  val gatewayPublicKey: String = "gw:7kL9xQ2m...vP4rT8nA=",
  val devicePublicKey: String = "pk:9fA4cW1d...e72BmZ0=",
  val sessionExpiry: String = "29d 18h remaining",
)

data class MockTelemetry(
  val networkType: String = "5G Cellular",
  val durationSeconds: Long = 0L,
  val downSpeedMbps: Double = 0.0,
  val upSpeedMbps: Double = 0.0,
  val routedDownBytes: Long = 0L,
  val routedUpBytes: Long = 0L,
  val overheadBytes: Long = 0L,
  val latencyMs: Int? = null,
  val routingMode: RoutingMode = RoutingMode.DirectUdp,
)

data class LowDataConfig(
  val enabled: Boolean = true,
  val keepaliveSeconds: Int = 120,
  val reconnectOnNetworkChangeOnly: Boolean = true,
  val idlePollingEnabled: Boolean = false,
)

data class DiagnosticChecks(
  val gatewayReachable: DiagnosticStatus = DiagnosticStatus.Pending,
  val authValid: DiagnosticStatus = DiagnosticStatus.Pending,
  val tunnelHandshake: DiagnosticStatus = DiagnosticStatus.Pending,
  val internetVerified: DiagnosticStatus = DiagnosticStatus.Pending,
  val gatewayDetail: String = "Waiting to probe home-gw.example.net:51820",
  val authDetail: String = "Device key stored in Keystore preview",
  val tunnelDetail: String = "No active WireGuard handshake",
  val internetDetail: String = "Internet check runs only after handshake",
)

data class MockPairingState(
  val step: PairingStep = PairingStep.Paired,
  val method: PairingMethod = PairingMethod.QrCode,
  val codeInput: String = "",
  val codeTtlSeconds: Int = 282,
  val inlineError: String? = null,
)

data class HomeLinkPreviewUiState(
  val tunnelState: TunnelPreviewState = TunnelPreviewState.Disconnected,
  val activeScenario: PreviewScenario = PreviewScenario.Healthy,
  val gateway: MockGatewayInfo = MockGatewayInfo(),
  val telemetry: MockTelemetry = MockTelemetry(),
  val lowData: LowDataConfig = LowDataConfig(),
  val diagnostics: DiagnosticChecks = DiagnosticChecks(),
  val pairing: MockPairingState = MockPairingState(),
)

class MockHomeLinkViewModel : ViewModel() {
  private val _uiState = MutableStateFlow(HomeLinkPreviewUiState())
  val uiState: StateFlow<HomeLinkPreviewUiState> = _uiState.asStateFlow()

  private var connectionJob: Job? = null
  private var tickerJob: Job? = null
  private var pairingTimerJob: Job? = null

  init {
    startPairingCountdown()
  }

  fun toggleTunnelConnection() {
    // Stage 4: Mock connection disabled; real VPN tunnel is driven by TunnelViewModel.
    disconnectTunnel()
  }

  private fun startSimulatedConnection() {
    // Intentionally disabled in Stage 4 so the UI never reports a fake Connected state.
    disconnectTunnel()
  }

  private fun startConnectedTicker() {
    tickerJob?.cancel()
    tickerJob = viewModelScope.launch {
      var tick = 0
      while (true) {
        delay(1000L)
        tick++
        _uiState.update { state ->
          if (state.tunnelState != TunnelPreviewState.Connected) return@update state
          val keepalivePulse = if (tick % 8 == 0) 96L else 0L
          val deltaDown = if (state.lowData.enabled) 185_000L else 420_000L
          val deltaUp = if (state.lowData.enabled) 42_000L else 110_000L
          val speedDown = if (state.lowData.enabled) 11.8 + (tick % 3) * 0.7 else 24.6 + (tick % 4) * 1.1
          val speedUp = if (state.lowData.enabled) 3.4 + (tick % 2) * 0.4 else 7.8 + (tick % 3) * 0.5
          state.copy(
            telemetry = state.telemetry.copy(
              durationSeconds = state.telemetry.durationSeconds + 1L,
              downSpeedMbps = speedDown,
              upSpeedMbps = speedUp,
              routedDownBytes = state.telemetry.routedDownBytes + deltaDown,
              routedUpBytes = state.telemetry.routedUpBytes + deltaUp,
              overheadBytes = state.telemetry.overheadBytes + keepalivePulse,
              latencyMs = 34 + (tick % 5),
            ),
          )
        }
      }
    }
  }

  fun disconnectTunnel() {
    connectionJob?.cancel()
    tickerJob?.cancel()
    _uiState.update { state ->
      state.copy(
        tunnelState = TunnelPreviewState.Disconnected,
        activeScenario = PreviewScenario.Healthy,
        telemetry = state.telemetry.copy(
          downSpeedMbps = 0.0,
          upSpeedMbps = 0.0,
          latencyMs = null,
        ),
        diagnostics = DiagnosticChecks(),
      )
    }
  }

  fun applyScenario(scenario: PreviewScenario) {
    connectionJob?.cancel()
    tickerJob?.cancel()

    if (scenario == PreviewScenario.Healthy) {
      _uiState.update { it.copy(activeScenario = scenario) }
      startSimulatedConnection()
      return
    }

    val errorState = when (scenario) {
      PreviewScenario.RouterOffline -> ScenarioPayload(
        routerStatus = "Offline · Last heartbeat 12m ago",
        networkType = "5G Cellular",
        routingMode = RoutingMode.None,
        latency = null,
        checks = DiagnosticChecks(
          gatewayReachable = DiagnosticStatus.Failed,
          authValid = DiagnosticStatus.Pending,
          tunnelHandshake = DiagnosticStatus.Pending,
          internetVerified = DiagnosticStatus.Pending,
          gatewayDetail = "Coordination reports home gateway offline",
          authDetail = "Skipped — gateway offline",
          tunnelDetail = "Not attempted",
          internetDetail = "Not attempted",
        ),
      )
      PreviewScenario.GatewayUnreachable -> ScenarioPayload(
        routerStatus = "Registered · UDP blocked (CGNAT suspected)",
        networkType = "5G Cellular",
        routingMode = RoutingMode.CgnatBlocked,
        latency = null,
        checks = DiagnosticChecks(
          gatewayReachable = DiagnosticStatus.Failed,
          authValid = DiagnosticStatus.Passed,
          tunnelHandshake = DiagnosticStatus.Failed,
          internetVerified = DiagnosticStatus.Pending,
          gatewayDetail = "Direct UDP & hole-punch timed out (CGNAT)",
          authDetail = "Coordination session valid",
          tunnelDetail = "No handshake response after 3 attempts",
          internetDetail = "Blocked — requires relay or port forward",
        ),
      )
      PreviewScenario.InvalidPairing -> ScenarioPayload(
        routerStatus = "Awaiting valid pairing token",
        networkType = "Wi-Fi",
        routingMode = RoutingMode.None,
        latency = null,
        checks = DiagnosticChecks(
          gatewayReachable = DiagnosticStatus.Passed,
          authValid = DiagnosticStatus.Failed,
          tunnelHandshake = DiagnosticStatus.Pending,
          internetVerified = DiagnosticStatus.Pending,
          gatewayDetail = "Gateway API reachable on LAN/WAN",
          authDetail = "6-digit pairing code expired or already used",
          tunnelDetail = "Peer not provisioned",
          internetDetail = "Not attempted",
        ),
      )
      PreviewScenario.AuthFailure -> ScenarioPayload(
        routerStatus = "Online · Peer key rejected",
        networkType = "5G Cellular",
        routingMode = RoutingMode.DirectUdp,
        latency = 41,
        checks = DiagnosticChecks(
          gatewayReachable = DiagnosticStatus.Passed,
          authValid = DiagnosticStatus.Failed,
          tunnelHandshake = DiagnosticStatus.Failed,
          internetVerified = DiagnosticStatus.Pending,
          gatewayDetail = "UDP socket reachable (41 ms)",
          authDetail = "Device public key revoked or session expired",
          tunnelDetail = "Handshake ignored by gateway",
          internetDetail = "Not attempted",
        ),
      )
      PreviewScenario.NoMobileData -> ScenarioPayload(
        routerStatus = "Unknown · No local uplink",
        networkType = "No Mobile Data",
        routingMode = RoutingMode.None,
        latency = null,
        checks = DiagnosticChecks(
          gatewayReachable = DiagnosticStatus.Failed,
          authValid = DiagnosticStatus.Pending,
          tunnelHandshake = DiagnosticStatus.Pending,
          internetVerified = DiagnosticStatus.Pending,
          gatewayDetail = "No active cellular or Wi-Fi interface",
          authDetail = "Cannot reach coordination server offline",
          tunnelDetail = "Tunnel interface idle",
          internetDetail = "No device uplink",
        ),
      )
      PreviewScenario.CarrierBlock -> ScenarioPayload(
        routerStatus = "Online · UDP 51820 filtered",
        networkType = "5G Cellular (Filtered)",
        routingMode = RoutingMode.UserRelay,
        latency = null,
        checks = DiagnosticChecks(
          gatewayReachable = DiagnosticStatus.Failed,
          authValid = DiagnosticStatus.Passed,
          tunnelHandshake = DiagnosticStatus.Failed,
          internetVerified = DiagnosticStatus.Pending,
          gatewayDetail = "Carrier drops UDP/51820 packets",
          authDetail = "HTTPS coordination auth succeeded",
          tunnelDetail = "WireGuard initiation packet lost in transit",
          internetDetail = "Enable fallback user relay",
        ),
      )
      PreviewScenario.Timeout -> ScenarioPayload(
        routerStatus = "Online · WAN probe timed out",
        networkType = "5G Cellular",
        routingMode = RoutingMode.NatHolePunch,
        latency = 290,
        checks = DiagnosticChecks(
          gatewayReachable = DiagnosticStatus.Passed,
          authValid = DiagnosticStatus.Passed,
          tunnelHandshake = DiagnosticStatus.Passed,
          internetVerified = DiagnosticStatus.Failed,
          gatewayDetail = "NAT hole-punch established",
          authDetail = "Peer authenticated",
          tunnelDetail = "Handshake OK (290 ms)",
          internetDetail = "Home WAN / DNS probe timed out after 5s",
        ),
      )
      PreviewScenario.Healthy -> error("Handled above")
    }

    _uiState.update { state ->
      state.copy(
        tunnelState = TunnelPreviewState.Error,
        activeScenario = scenario,
        gateway = state.gateway.copy(
          isPaired = true,
          routerStatusLabel = errorState.routerStatus,
        ),
        telemetry = state.telemetry.copy(
          networkType = errorState.networkType,
          downSpeedMbps = 0.0,
          upSpeedMbps = 0.0,
          latencyMs = errorState.latency,
          routingMode = errorState.routingMode,
        ),
        diagnostics = errorState.checks,
      )
    }
  }

  fun setLowDataEnabled(enabled: Boolean) {
    _uiState.update { state ->
      val keepalive = if (enabled && state.lowData.keepaliveSeconds < 60) 120 else if (!enabled) 25 else state.lowData.keepaliveSeconds
      state.copy(
        lowData = state.lowData.copy(
          enabled = enabled,
          keepaliveSeconds = keepalive,
          reconnectOnNetworkChangeOnly = if (enabled) true else state.lowData.reconnectOnNetworkChangeOnly,
          idlePollingEnabled = false,
        ),
      )
    }
  }

  fun setKeepaliveSeconds(seconds: Int) {
    _uiState.update { state ->
      state.copy(lowData = state.lowData.copy(keepaliveSeconds = seconds.coerceIn(25, 300)))
    }
  }

  fun setReconnectOnNetworkChangeOnly(enabled: Boolean) {
    _uiState.update { state ->
      state.copy(lowData = state.lowData.copy(reconnectOnNetworkChangeOnly = enabled))
    }
  }

  // Pairing Wizard Preview Actions
  fun setPairingMethod(method: PairingMethod) {
    _uiState.update { state ->
      state.copy(pairing = state.pairing.copy(method = method, inlineError = null))
    }
  }

  fun updatePairingCode(code: String) {
    val digitsOnly = code.filter { it.isDigit() }.take(6)
    _uiState.update { state ->
      state.copy(pairing = state.pairing.copy(codeInput = digitsOnly, inlineError = null))
    }
  }

  fun simulateQrPairing() {
    _uiState.update { state ->
      state.copy(
        pairing = state.pairing.copy(
          step = PairingStep.KeyExchange,
          inlineError = null,
        ),
      )
    }
  }

  fun submitPairingCode() {
    val code = _uiState.value.pairing.codeInput
    if (code.length != 6) {
      _uiState.update { state ->
        state.copy(
          pairing = state.pairing.copy(
            inlineError = "Enter all 6 digits from your home gateway.",
          ),
        )
      }
      return
    }
    if (code == "000000") {
      _uiState.update { state ->
        state.copy(
          pairing = state.pairing.copy(
            inlineError = "Invalid pairing code: single-use token expired or already claimed.",
          ),
        )
      }
      return
    }
    _uiState.update { state ->
      state.copy(
        pairing = state.pairing.copy(
          step = PairingStep.KeyExchange,
          inlineError = null,
        ),
      )
    }
  }

  fun backToPairingCapture() {
    _uiState.update { state ->
      state.copy(pairing = state.pairing.copy(step = PairingStep.Capture, inlineError = null))
    }
  }

  fun completeSimulatedPairing() {
    _uiState.update { state ->
      state.copy(
        gateway = MockGatewayInfo(isPaired = true),
        pairing = state.pairing.copy(
          step = PairingStep.Paired,
          codeInput = "",
          inlineError = null,
        ),
      )
    }
  }

  fun revokePairing() {
    connectionJob?.cancel()
    tickerJob?.cancel()
    _uiState.update { state ->
      state.copy(
        tunnelState = TunnelPreviewState.Disconnected,
        activeScenario = PreviewScenario.Healthy,
        gateway = state.gateway.copy(
          isPaired = false,
          routerStatusLabel = "Revoked · Pair required",
        ),
        telemetry = MockTelemetry(networkType = state.telemetry.networkType),
        diagnostics = DiagnosticChecks(),
        pairing = MockPairingState(
          step = PairingStep.Capture,
          method = state.pairing.method,
          codeTtlSeconds = 300,
        ),
      )
    }
  }

  private fun startPairingCountdown() {
    pairingTimerJob?.cancel()
    pairingTimerJob = viewModelScope.launch {
      while (true) {
        delay(1000L)
        _uiState.update { state ->
          val nextTtl = if (state.pairing.codeTtlSeconds <= 1) 300 else state.pairing.codeTtlSeconds - 1
          state.copy(pairing = state.pairing.copy(codeTtlSeconds = nextTtl))
        }
      }
    }
  }

  override fun onCleared() {
    super.onCleared()
    connectionJob?.cancel()
    tickerJob?.cancel()
    pairingTimerJob?.cancel()
  }

  private data class ScenarioPayload(
    val routerStatus: String,
    val networkType: String,
    val routingMode: RoutingMode,
    val latency: Int?,
    val checks: DiagnosticChecks,
  )
}

fun formatDuration(totalSeconds: Long): String {
  val hrs = totalSeconds / 3600
  val mins = (totalSeconds % 3600) / 60
  val secs = totalSeconds % 60
  return "%02d:%02d:%02d".format(hrs, mins, secs)
}

fun formatCountdown(totalSeconds: Int): String {
  val mins = totalSeconds / 60
  val secs = totalSeconds % 60
  return "%02d:%02d".format(mins, secs)
}

fun formatBytes(bytes: Long): String {
  if (bytes < 1024L) return "$bytes B"
  val kb = bytes / 1024.0
  if (kb < 1024.0) return "%.1f KB".format(kb)
  val mb = kb / 1024.0
  if (mb < 1024.0) return "%.2f MB".format(mb)
  val gb = mb / 1024.0
  return "%.2f GB".format(gb)
}
