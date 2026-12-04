package com.example

import com.example.diagnostics.DiagnosticCheckId
import com.example.diagnostics.DiagnosticReportFormatter
import com.example.diagnostics.DiagnosticRowStatus
import com.example.diagnostics.DiagnosticsProbeBackend
import com.example.diagnostics.DiagnosticsRunner
import com.example.diagnostics.DiagnosticsUiState
import com.example.diagnostics.DiagnosticsVaultReader
import com.example.diagnostics.GatewayHttpStatusProbe
import com.example.diagnostics.GatewayStatusReport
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage5DiagnosticsTest {

  private fun samplePairedConfig(endpoint: String = "203.0.113.42:51820") = PairedGatewayConfig(
    gatewayName = "Home-Pi4-GW",
    gatewayUrl = "https://192.168.1.50:8443",
    gatewayPublicKey = "gAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAE=",
    gatewayFingerprint = "sha256/47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=",
    endpoint = endpoint,
    tunnelIp = "10.66.0.2/32",
    dnsServers = listOf("10.66.0.1"),
    sessionExpiresAtIso = "2027-01-01T00:00:00Z",
    pairedAtEpochMillis = 1_700_000_000_000L,
  )

  @Test
  fun `report formatter redacts public IPs, tokens, fingerprints, and keys`() {
    val paired = samplePairedConfig(endpoint = "198.51.100.77:51820")
    val telemetry = TunnelTelemetrySnapshot(
      state = TunnelConnectionState.ERROR,
      error = TunnelError.CARRIER_BLOCKED,
      errorDetail = "Bearer superSecretToken123 failed against 198.51.100.77 with key xAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      rxBytes = 2048L,
      txBytes = 1024L,
      overheadBytes = 300L,
      networkType = "Mobile Data",
      latencyHistoryMs = listOf(28L, 35L, 31L),
    )

    val report = DiagnosticReportFormatter.formatReport(
      uiState = DiagnosticsUiState(
        lastRunTimestampIso = "2026-12-01T12:00:00Z",
        activeError = TunnelError.CARRIER_BLOCKED,
        activeErrorDetail = telemetry.errorDetail,
        latencyHistoryMs = telemetry.latencyHistoryMs,
        routingModeLabel = "Disconnected",
      ),
      telemetry = telemetry,
      paired = paired,
      generatedAt = Instant.parse("2026-12-01T12:00:05Z"),
    )

    assertFalse(report.contains("198.51.100.77"))
    assertFalse(report.contains("superSecretToken123"))
    assertFalse(report.contains("xAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="))
    assertFalse(report.contains("47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU="))
    assertTrue(report.contains("198.51.x.x"))
    assertTrue(report.contains("Carrier blocks the connection"))
    assertTrue(report.contains("tunnel_overhead=300 B"))
  }

  @Test
  fun `all seven Stage 5 errors define plain-language title, cause, and fix`() {
    val required = listOf(
      TunnelError.HOME_ROUTER_OFFLINE,
      TunnelError.GATEWAY_UNREACHABLE,
      TunnelError.INVALID_PAIRING,
      TunnelError.AUTH_FAILED,
      TunnelError.NO_NETWORK,
      TunnelError.CARRIER_BLOCKED,
      TunnelError.TUNNEL_TIMEOUT,
    )
    required.forEach { err ->
      assertTrue(err.title.isNotBlank())
      assertTrue(err.likelyCause.isNotBlank())
      assertTrue(err.suggestedFix.isNotBlank())
    }
    assertTrue(TunnelError.CARRIER_BLOCKED.suggestedFix.contains("relay", ignoreCase = true))
  }

  @Test
  fun `runner distinguishes no network at all from network ok with unreachable gateway`() = runBlocking {
    val fakeVault = object : DiagnosticsVaultReader {
      override suspend fun getPairedGateway() = samplePairedConfig()
      override suspend fun hasPrivateKey() = true
    }

    val offlineRunner = DiagnosticsRunner(
      vaultReader = fakeVault,
      probeBackend = FakeProbeBackend(hasNet = false, resolved = emptyList()),
    )
    val offlineResult = offlineRunner.runSequentialChecks(TunnelTelemetrySnapshot()) {}
    val offlineGwCheck = offlineResult.checks.first { it.id == DiagnosticCheckId.GATEWAY_REACHABLE }
    assertEquals(DiagnosticRowStatus.FAIL, offlineGwCheck.status)
    assertEquals(TunnelError.NO_NETWORK, offlineResult.detectedError)

    val unreachableRunner = DiagnosticsRunner(
      vaultReader = fakeVault,
      probeBackend = FakeProbeBackend(
        hasNet = true,
        resolved = listOf(InetAddress.getByName("192.0.2.10")),
        udpOutcome = UdpProbeOutcome.Unreachable("ICMP Port Unreachable"),
      ),
    )
    val unreachableResult = unreachableRunner.runSequentialChecks(TunnelTelemetrySnapshot()) {}
    val unreachableGwCheck = unreachableResult.checks.first { it.id == DiagnosticCheckId.GATEWAY_REACHABLE }
    assertEquals(DiagnosticRowStatus.FAIL, unreachableGwCheck.status)
    assertEquals(TunnelError.GATEWAY_UNREACHABLE, unreachableResult.detectedError)
  }

  @Test
  fun `runner reports all checks passing when tunnel handshake, internet, and status succeed`() = runBlocking {
    val fakeVault = object : DiagnosticsVaultReader {
      override suspend fun getPairedGateway() = samplePairedConfig()
      override suspend fun hasPrivateKey() = true
    }

    val connectedRunner = DiagnosticsRunner(
      vaultReader = fakeVault,
      probeBackend = FakeProbeBackend(
        hasNet = true,
        onWifi = true,
        resolved = listOf(InetAddress.getByName("192.168.1.50")),
        liveWg = WireGuardLiveInspection(
          backendUp = true,
          handshakeAgeSeconds = 12L,
          rxBytes = 5000L,
          txBytes = 2500L,
        ),
        statusProbe = GatewayHttpStatusProbe.Ok200(
          report = GatewayStatusReport(
            gatewayName = "Home-Pi4-GW",
            interfaceName = "wg0",
            uptimeSeconds = 3600L,
            activePeers = 2,
            connectedPeers = 1,
          ),
          rttMs = 18L,
        ),
        tunnelInternetOk = true,
        tunnelRttMs = 24L,
      ),
    )

    val result = connectedRunner.runSequentialChecks(
      TunnelTelemetrySnapshot(
        state = TunnelConnectionState.CONNECTED,
        rxBytes = 5000L,
        txBytes = 2500L,
        overheadBytes = 600L,
      ),
    ) {}

    assertTrue(result.checks.all { it.status == DiagnosticRowStatus.PASS })
    assertEquals(24L, result.measuredLatencyMs)
  }

  private class FakeProbeBackend(
    private val hasNet: Boolean,
    private val onWifi: Boolean = false,
    private val resolved: List<InetAddress>,
    private val udpOutcome: UdpProbeOutcome = UdpProbeOutcome.Reachable("UDP/51820 open", 10L),
    private val statusProbe: GatewayHttpStatusProbe = GatewayHttpStatusProbe.Unreachable("Unreachable"),
    private val tunnelInternetOk: Boolean = false,
    private val tunnelRttMs: Long? = null,
    private val liveWg: WireGuardLiveInspection = WireGuardLiveInspection(false, null, 0L, 0L),
  ) : DiagnosticsProbeBackend {
    override fun hasPhysicalConnectivity() = hasNet
    override fun currentNetworkType() = if (!hasNet) "Offline" else if (onWifi) "Wi-Fi" else "Mobile Data"
    override fun isOnWifi() = onWifi
    override fun isOnCellular() = hasNet && !onWifi
    override suspend fun resolveEndpoint(endpoint: String) = resolved
    override suspend fun probeUdp(address: InetAddress, port: Int) = udpOutcome
    override suspend fun probeGatewayStatus(paired: PairedGatewayConfig, tunnelConnected: Boolean) = statusProbe
    override suspend fun verifyPhysicalInternetOutsideVpn() = hasNet
    override suspend fun verifyInternetThroughTunnel() = tunnelInternetOk to 22L
    override suspend fun measureTunnelGatewayLatency(tunnelIpCidr: String) = tunnelRttMs
    override suspend fun readWireGuardLiveState(gatewayPublicKey: String) = liveWg
  }
}
