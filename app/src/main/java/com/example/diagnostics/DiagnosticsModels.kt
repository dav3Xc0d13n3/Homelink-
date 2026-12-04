package com.example.diagnostics

import com.example.vpn.TunnelError

sealed class CheckOutcome {
  data class Pass(val detail: String, val measuredLatencyMs: Long? = null) : CheckOutcome()
  data class Fail(val reason: String, val mappedError: TunnelError? = null) : CheckOutcome()
  data class Skipped(val reason: String) : CheckOutcome()
}

enum class DiagnosticRowStatus {
  NOT_RUN,
  RUNNING,
  PASS,
  FAIL,
  SKIPPED,
}

enum class DiagnosticCheckId(val label: String) {
  GATEWAY_REACHABLE("Home gateway reachable"),
  RELAY_PATH("Relay path"),
  AUTHENTICATION_OK("Authentication successful"),
  TUNNEL_ESTABLISHED("Tunnel established"),
  INTERNET_VERIFIED("Internet connectivity verified"),
  ROUTING_MODE("Current routing mode"),
  MOBILE_DATA_USAGE("Mobile data usage"),
  HOME_INTERNET_STATUS("Home internet status"),
  CONNECTION_LATENCY("Connection latency"),
}

data class DiagnosticCheckItem(
  val id: DiagnosticCheckId,
  val label: String = id.label,
  val status: DiagnosticRowStatus = DiagnosticRowStatus.NOT_RUN,
  val detail: String = "Not run yet",
)

data class GatewayStatusReport(
  val gatewayName: String,
  val interfaceName: String,
  val uptimeSeconds: Long,
  val activePeers: Int,
  val connectedPeers: Int,
)

data class DiagnosticsUiState(
  val isRunning: Boolean = false,
  val lastRunTimestampIso: String? = null,
  val checks: List<DiagnosticCheckItem> = defaultDiagnosticChecks(),
  val activeError: TunnelError? = null,
  val activeErrorDetail: String? = null,
  val latencyHistoryMs: List<Long> = emptyList(),
  val lastLatencyMs: Long? = null,
  val routedTrafficBytes: Long = 0L,
  val tunnelOverheadBytes: Long = 0L,
  val routingModeLabel: String = "Disconnected",
  val keepaliveSeconds: Int = 120,
  val reconnectOnNetworkChangeOnly: Boolean = true,
  val reportCopied: Boolean = false,
)

fun defaultDiagnosticChecks(): List<DiagnosticCheckItem> =
  DiagnosticCheckId.entries.map { id ->
    DiagnosticCheckItem(
      id = id,
      label = id.label,
      status = DiagnosticRowStatus.NOT_RUN,
      detail = "Not run yet",
    )
  }

fun CheckOutcome.toRowStatus(): DiagnosticRowStatus = when (this) {
  is CheckOutcome.Pass -> DiagnosticRowStatus.PASS
  is CheckOutcome.Fail -> DiagnosticRowStatus.FAIL
  is CheckOutcome.Skipped -> DiagnosticRowStatus.SKIPPED
}

fun CheckOutcome.toDetailText(): String = when (this) {
  is CheckOutcome.Pass -> detail
  is CheckOutcome.Fail -> reason
  is CheckOutcome.Skipped -> reason
}
