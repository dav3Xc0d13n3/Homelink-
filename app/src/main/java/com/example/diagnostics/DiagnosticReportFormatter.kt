package com.example.diagnostics

import com.example.pairing.PairedGatewayConfig
import com.example.ui.preview.formatBytes
import com.example.vpn.TunnelTelemetrySnapshot
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object DiagnosticReportFormatter {

  private val ipv4Regex = Regex("""\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b""")
  private val ipv6Regex = Regex("""\b(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}\b""")
  private val bearerRegex = Regex("""(?i)Bearer\s+[A-Za-z0-9\-._~+/]+=*""")
  private val wireGuardKeyRegex = Regex("""\b[A-Za-z0-9+/]{42,44}={0,2}\b""")
  private val shaFingerprintRegex = Regex("""(?i)\bsha256/[A-Za-z0-9+/=]{20,}|\b[0-9a-f]{64}\b""")

  fun formatReport(
    uiState: DiagnosticsUiState,
    telemetry: TunnelTelemetrySnapshot,
    paired: PairedGatewayConfig?,
    generatedAt: Instant = Instant.now(),
  ): String {
    val localTime = DateTimeFormatter.ISO_OFFSET_DATE_TIME
      .withZone(ZoneId.systemDefault())
      .format(generatedAt)

    val gatewaySummary = if (paired == null) {
      "Not paired"
    } else {
      "${paired.gatewayName} (${redactSensitiveText(paired.endpoint)})"
    }

    val history = uiState.latencyHistoryMs.ifEmpty { telemetry.latencyHistoryMs }
    val latencySummary = if (history.isEmpty()) {
      uiState.lastLatencyMs?.let { "$it ms" } ?: "N/A"
    } else {
      val min = history.min()
      val avg = history.average().toLong()
      val max = history.max()
      "latest=${history.last()} ms (min=${min}ms, avg=${avg}ms, max=${max}ms, samples=${history.size})"
    }

    return buildString {
      appendLine("HomeLink Diagnostic Report")
      appendLine("Generated (UTC): $generatedAt")
      appendLine("Generated (Local): $localTime")
      appendLine("Last Check Run: ${uiState.lastRunTimestampIso ?: "Not run yet"}")
      appendLine("Network Type: ${telemetry.networkType}")
      appendLine("Gateway: $gatewaySummary")
      appendLine("Relay Endpoint: ${if (paired?.isRelayEndpoint == true) "Yes" else "No"}")
      appendLine("Routing Mode: ${uiState.routingModeLabel}")
      appendLine(
        "Mobile Data Usage: routed=${formatBytes(telemetry.routedBytes)} " +
          "(rx=${formatBytes(telemetry.rxBytes)}, tx=${formatBytes(telemetry.txBytes)}), " +
          "tunnel_overhead=${formatBytes(telemetry.overheadBytes)}",
      )
      appendLine("Low-Data Config: keepalive=${uiState.keepaliveSeconds}s, reconnect_on_network_change=${uiState.reconnectOnNetworkChangeOnly}")
      appendLine("Latency: $latencySummary")

      val err = uiState.activeError ?: telemetry.error
      if (err != null) {
        appendLine("Active Error: ${err.title}")
        appendLine("Likely Cause: ${redactSensitiveText(err.likelyCause)}")
        appendLine("Suggested Fix: ${redactSensitiveText(err.suggestedFix)}")
        val detail = uiState.activeErrorDetail ?: telemetry.errorDetail
        if (!detail.isNullOrBlank()) {
          appendLine("Error Detail: ${redactSensitiveText(detail)}")
        }
      } else {
        appendLine("Active Error: None")
      }

      appendLine()
      appendLine("Diagnostic Checks:")
      uiState.checks.forEach { item ->
        val badge = when (item.status) {
          DiagnosticRowStatus.PASS -> "PASS"
          DiagnosticRowStatus.FAIL -> "FAIL"
          DiagnosticRowStatus.SKIPPED -> "SKIPPED"
          DiagnosticRowStatus.RUNNING -> "RUNNING"
          DiagnosticRowStatus.NOT_RUN -> "NOT_RUN"
        }
        appendLine("- [$badge] ${item.label}: ${redactSensitiveText(item.detail)}")
      }
    }.trimEnd()
  }

  /**
   * Redacts public IPv4/IPv6 addresses, bearer tokens, fingerprints, and base64 keys
   * so diagnostic reports never leak private keys, tokens, or full public IPs.
   */
  fun redactSensitiveText(input: String): String {
    var out = bearerRegex.replace(input, "Bearer [redacted]")
    out = shaFingerprintRegex.replace(out, "[redacted-fingerprint]")
    out = wireGuardKeyRegex.replace(out, "[redacted-key]")
    out = ipv4Regex.replace(out) { match ->
      val o1 = match.groupValues[1].toIntOrNull() ?: 0
      val o2 = match.groupValues[2].toIntOrNull() ?: 0
      val o3 = match.groupValues[3].toIntOrNull() ?: 0
      val o4 = match.groupValues[4].toIntOrNull() ?: 0
      val valid = o1 in 0..255 && o2 in 0..255 && o3 in 0..255 && o4 in 0..255
      if (!valid) return@replace match.value
      val isPrivateOrTunnel = o1 == 10 ||
        (o1 == 192 && o2 == 168) ||
        (o1 == 172 && o2 in 16..31) ||
        o1 == 127 ||
        (o1 == 169 && o2 == 254)
      if (isPrivateOrTunnel) match.value else "$o1.$o2.x.x"
    }
    out = ipv6Regex.replace(out) { match ->
      val text = match.value
      if (text == "::/0" || text == "::1" || text.startsWith("fe80:", ignoreCase = true) || text.startsWith("fd", ignoreCase = true)) {
        text
      } else {
        "[redacted-ipv6]"
      }
    }
    return out
  }
}
