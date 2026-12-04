package com.example

import com.example.diagnostics.DiagnosticCheckId
import com.example.diagnostics.DiagnosticReportFormatter
import com.example.diagnostics.DiagnosticRowStatus
import com.example.diagnostics.DiagnosticsProbeBackend
import com.example.diagnostics.DiagnosticsRunner
import com.example.diagnostics.DiagnosticsUiState
import com.example.diagnostics.DiagnosticsVaultReader
import com.example.diagnostics.GatewayHttpStatusProbe
import com.example.diagnostics.WireGuardLiveInspection
import com.example.pairing.PairedGatewayConfig
import com.example.vpn.TunnelConnectionState
import com.example.vpn.TunnelError
import com.example.vpn.TunnelTelemetrySnapshot
import com.example.vpn.UdpProbeOutcome
import java.net.InetAddress
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage8RelayTest {

  private fun relayPairedConfig(isRelay: Boolean) = PairedGatewayConfig(
    gatewayName = "Home-Pi4-GW",
    gatewayUrl = "https://192.168.1.50:8443",
    gatewayPublicKey = "gAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAE=",
    gatewayFingerprint = "sha256/47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=",
    endpoint = if (isRelay) "203.0.113.88:51820" else "home.example.net:51820",
    tunnelIp = "10.66.0.2/32",
    dnsServers = listOf("1.1.1.1"),
    sessionExpiresAtIso = "2027-01-01T00:00:00Z",
    pairedAtEpochMillis = 1_700_000_000_000L,
    isRelayEndpoint = isRelay,
    relayLinkPort = if (isRelay) 51821 else null,
  )

  @Test
  fun `diagnostics reports Relay path row for relay and direct endpoints`() = runBlocking {
    val directRunner = DiagnosticsRunner(
      vaultReader = fakeVault(relayPairedConfig(isRelay = false)),
      probeBackend = PortAwareProbeBackend(portOutcomes = mapOf(51820 to UdpProbeOutcome.Reachable("open", 10L))),
    )
    val directRes = directRunner.runSequentialChecks(TunnelTelemetrySnapshot()) {}
    val directRow = directRes.checks.first { it.id == DiagnosticCheckId.RELAY_PATH }
    assertEquals(DiagnosticRowStatus.PASS, directRow.status)
    assertTrue(directRow.detail.contains("Endpoint is a relay: No"))

    val relayRunner = DiagnosticsRunner(
      vaultReader = fakeVault(relayPairedConfig(isRelay = true)),
      probeBackend = PortAwareProbeBackend(
        portOutcomes = mapOf(
          51820 to UdpProbeOutcome.Reachable("open", 18L),
          51821 to UdpProbeOutcome.Reachable("link open", 18L),
        ),
      ),
    )
    val relayRes = relayRunner.runSequentialChecks(TunnelTelemetrySnapshot()) {}
    val relayRow = relayRes.checks.first { it.id == DiagnosticCheckId.RELAY_PATH }
    assertEquals(DiagnosticRowStatus.PASS, relayRow.status)
    assertTrue(relayRow.detail.contains("Endpoint is a relay: Yes"))
  }

  @Test
  fun `relay reachable while home gateway link down maps to Home gateway offline`() = runBlocking {
    val runner = DiagnosticsRunner(
      vaultReader = fakeVault(relayPairedConfig(isRelay = true)),
      probeBackend = PortAwareProbeBackend(
        portOutcomes = mapOf(
          51820 to UdpProbeOutcome.Unreachable("DNAT target unreachable"),
          51821 to UdpProbeOutcome.Reachable("VPS wg-link open", 15L),
        ),
      ),
    )

    val result = runner.runSequentialChecks(TunnelTelemetrySnapshot()) {}
    val gwCheck = result.checks.first { it.id == DiagnosticCheckId.GATEWAY_REACHABLE }
    assertEquals(DiagnosticRowStatus.FAIL, gwCheck.status)
    assertEquals(TunnelError.HOME_GATEWAY_OFFLINE, result.detectedError)
    assertEquals("Home gateway offline", result.detectedError?.title)
  }

  @Test
  fun `relay and link port both unreachable maps to Gateway unreachable`() = runBlocking {
    val runner = DiagnosticsRunner(
      vaultReader = fakeVault(relayPairedConfig(isRelay = true)),
      probeBackend = PortAwareProbeBackend(
        portOutcomes = mapOf(
          51820 to UdpProbeOutcome.Unreachable("Timeout"),
          51821 to UdpProbeOutcome.Unreachable("Timeout"),
        ),
      ),
    )

    val result = runner.runSequentialChecks(TunnelTelemetrySnapshot()) {}
    assertEquals(TunnelError.GATEWAY_UNREACHABLE, result.detectedError)
  }

  @Test
  fun `diagnostic report includes relay endpoint disclosure`() {
    val report = DiagnosticReportFormatter.formatReport(
      uiState = DiagnosticsUiState(routingModeLabel = "Full tunnel"),
      telemetry = TunnelTelemetrySnapshot(state = TunnelConnectionState.CONNECTED),
      paired = relayPairedConfig(isRelay = true),
      generatedAt = Instant.parse("2026-12-01T12:00:00Z"),
    )
    assertTrue(report.contains("Relay Endpoint: Yes"))
  }

  private fun fakeVault(config: PairedGatewayConfig) = object : DiagnosticsVaultReader {
    override suspend fun getPairedGateway() = config
    override suspend fun hasPrivateKey() = true
  }

  private class PortAwareProbeBackend(
    private val portOutcomes: Map<Int, UdpProbeOutcome>,
  ) : DiagnosticsProbeBackend {
    override fun hasPhysicalConnectivity() = true
    override fun currentNetworkType() = "Mobile Data"
    override fun isOnWifi() = false
    override fun isOnCellular() = true
    override suspend fun resolveEndpoint(endpoint: String) = listOf(InetAddress.getByName("192.0.2.88"))
    override suspend fun probeUdp(address: InetAddress, port: Int): UdpProbeOutcome =
      portOutcomes[port] ?: UdpProbeOutcome.Unreachable("closed")
    override suspend fun probeGatewayStatus(paired: PairedGatewayConfig, tunnelConnected: Boolean) =
      GatewayHttpStatusProbe.NotAttempted
    override suspend fun verifyPhysicalInternetOutsideVpn() = true
    override suspend fun verifyInternetThroughTunnel() = false to null
    override suspend fun measureTunnelGatewayLatency(tunnelIpCidr: String) = null
    override suspend fun readWireGuardLiveState(gatewayPublicKey: String) =
      WireGuardLiveInspection(backendUp = false, handshakeAgeSeconds = null, rxBytes = 0L, txBytes = 0L)
  }
}
