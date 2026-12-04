package com.example.diagnostics

import android.content.Context
import com.example.pairing.FingerprintTlsClientFactory
import com.example.pairing.PairedGatewayConfig
import com.example.security.KeystoreSecureVault
import com.example.ui.preview.formatBytes
import com.example.ui.preview.formatDuration
import com.example.vpn.GoBackendHolder
import com.example.vpn.NetworkProbeHelper
import com.example.vpn.TunnelConnectionState
import com.example.vpn.TunnelError
import com.example.vpn.TunnelRepository
import com.example.vpn.TunnelTelemetrySnapshot
import com.example.vpn.UdpProbeOutcome
import com.wireguard.android.backend.Tunnel
import com.wireguard.crypto.Key
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject

sealed class GatewayHttpStatusProbe {
  data class Ok200(val report: GatewayStatusReport, val rttMs: Long) : GatewayHttpStatusProbe()
  data class AuthRequired401(val rttMs: Long) : GatewayHttpStatusProbe()
  data class HttpError(val code: Int, val rttMs: Long) : GatewayHttpStatusProbe()
  data class Unreachable(val reason: String) : GatewayHttpStatusProbe()
  data object NotAttempted : GatewayHttpStatusProbe()
}

interface DiagnosticsProbeBackend {
  fun hasPhysicalConnectivity(): Boolean
  fun currentNetworkType(): String
  fun isOnWifi(): Boolean
  fun isOnCellular(): Boolean
  suspend fun resolveEndpoint(endpoint: String): List<InetAddress>
  suspend fun probeUdp(address: InetAddress, port: Int): UdpProbeOutcome
  suspend fun probeGatewayStatus(paired: PairedGatewayConfig, tunnelConnected: Boolean): GatewayHttpStatusProbe
  suspend fun verifyPhysicalInternetOutsideVpn(): Boolean
  suspend fun verifyInternetThroughTunnel(): Pair<Boolean, Long?>
  suspend fun measureTunnelGatewayLatency(tunnelIpCidr: String): Long?
  suspend fun readWireGuardLiveState(gatewayPublicKey: String): WireGuardLiveInspection
}

data class WireGuardLiveInspection(
  val backendUp: Boolean,
  val handshakeAgeSeconds: Long?,
  val rxBytes: Long,
  val txBytes: Long,
)

class AndroidDiagnosticsProbeBackend(
  private val context: Context,
) : DiagnosticsProbeBackend {

  override fun hasPhysicalConnectivity(): Boolean = NetworkProbeHelper.hasPhysicalConnectivity(context)

  override fun currentNetworkType(): String = NetworkProbeHelper.currentNetworkType(context)

  override fun isOnWifi(): Boolean = NetworkProbeHelper.isOnWifi(context)

  override fun isOnCellular(): Boolean = NetworkProbeHelper.isOnCellular(context)

  override suspend fun resolveEndpoint(endpoint: String): List<InetAddress> =
    NetworkProbeHelper.resolveEndpointAddresses(endpoint)

  override suspend fun probeUdp(address: InetAddress, port: Int): UdpProbeOutcome =
    NetworkProbeHelper.probeUdpEndpoint(address, port)

  override suspend fun probeGatewayStatus(
    paired: PairedGatewayConfig,
    tunnelConnected: Boolean,
  ): GatewayHttpStatusProbe = withContext(Dispatchers.IO) {
    val urlsToTry = buildList {
      val base = paired.gatewayUrl.trim().trimEnd('/')
      if (base.isNotEmpty()) {
        add("$base/status")
      }
      if (tunnelConnected) {
        val tunnelGw = NetworkProbeHelper.deriveGatewayTunnelIp(paired.tunnelIp)
        val port = base.toHttpUrlOrNull()?.port ?: 8443
        if (!tunnelGw.isNullOrBlank()) {
          val tunnelUrl = "https://$tunnelGw:$port/status"
          if (!contains(tunnelUrl)) add(tunnelUrl)
        }
      }
    }

    if (urlsToTry.isEmpty()) {
      return@withContext GatewayHttpStatusProbe.Unreachable("Missing gateway HTTPS URL")
    }

    val client = runCatching {
      FingerprintTlsClientFactory.createClient(paired.gatewayFingerprint)
        .newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()
    }.getOrElse { ex ->
      return@withContext GatewayHttpStatusProbe.Unreachable(ex.message ?: "TLS pin client error")
    }

    var lastFailure = "Gateway /status timed out"
    for (url in urlsToTry) {
      val startNs = System.nanoTime()
      val outcome = runCatching {
        val request = Request.Builder()
          .url(url)
          .get()
          .header("Accept", "application/json")
          .build()
        client.newCall(request).execute().use { response ->
          val rtt = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
          val body = response.body?.string().orEmpty()
          val controlBytes = 520L + response.headers.byteCount() + body.toByteArray(Charsets.UTF_8).size
          com.example.lowdata.DataAccountingStore.recordApiControlCall(
            context = context,
            networkKind = NetworkProbeHelper.accountingNetworkKind(context),
            estimatedControlBytes = controlBytes,
          )
          when (response.code) {
            200 -> {
              val json = JSONObject(body)
              GatewayHttpStatusProbe.Ok200(
                report = GatewayStatusReport(
                  gatewayName = json.optString("gateway_name", paired.gatewayName),
                  interfaceName = json.optString("interface", "wg0"),
                  uptimeSeconds = json.optLong("uptime_seconds", 0L),
                  activePeers = json.optInt("active_peers", 0),
                  connectedPeers = json.optInt("connected_peers", 0),
                ),
                rttMs = rtt,
              )
            }
            401, 403 -> GatewayHttpStatusProbe.AuthRequired401(rttMs = rtt)
            else -> GatewayHttpStatusProbe.HttpError(code = response.code, rttMs = rtt)
          }
        }
      }.getOrElse { ex ->
        lastFailure = ex.message ?: "Connection failed"
        null
      }
      if (outcome != null) return@withContext outcome
    }

    GatewayHttpStatusProbe.Unreachable(lastFailure)
  }

  override suspend fun verifyPhysicalInternetOutsideVpn(): Boolean =
    NetworkProbeHelper.verifyPhysicalInternetBypassingVpn(context)

  override suspend fun verifyInternetThroughTunnel(): Pair<Boolean, Long?> {
    val startNs = System.nanoTime()
    val ok = NetworkProbeHelper.verifyInternetThroughTunnel(context)
    val rtt = if (ok) ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L) else null
    return ok to rtt
  }

  override suspend fun measureTunnelGatewayLatency(tunnelIpCidr: String): Long? =
    NetworkProbeHelper.measureGatewayLatencyMs(tunnelIpCidr)

  override suspend fun readWireGuardLiveState(gatewayPublicKey: String): WireGuardLiveInspection =
    withContext(Dispatchers.IO) {
      val tunnel = GoBackendHolder.activeTunnel
      if (tunnel == null) {
        return@withContext WireGuardLiveInspection(
          backendUp = false,
          handshakeAgeSeconds = null,
          rxBytes = 0L,
          txBytes = 0L,
        )
      }
      val backend = GoBackendHolder.get(context)
      val stateUp = runCatching { backend.getState(tunnel) == Tunnel.State.UP }.getOrDefault(false)
      val stats = runCatching { backend.getStatistics(tunnel) }.getOrNull()
      val key = runCatching { Key.fromBase64(gatewayPublicKey.trim()) }.getOrNull()
      val handshakeEpoch = if (key != null) stats?.peer(key)?.latestHandshakeEpochMillis() ?: 0L else 0L
      val ageSec = if (handshakeEpoch > 0L) {
        ((System.currentTimeMillis() - handshakeEpoch) / 1000L).coerceAtLeast(0L)
      } else {
        null
      }
      WireGuardLiveInspection(
        backendUp = stateUp,
        handshakeAgeSeconds = ageSec,
        rxBytes = stats?.totalRx() ?: 0L,
        txBytes = stats?.totalTx() ?: 0L,
      )
    }
}

interface DiagnosticsVaultReader {
  suspend fun getPairedGateway(): PairedGatewayConfig?
  suspend fun hasPrivateKey(): Boolean
}

class KeystoreDiagnosticsVaultReader(
  private val vault: KeystoreSecureVault,
) : DiagnosticsVaultReader {
  override suspend fun getPairedGateway(): PairedGatewayConfig? = vault.getPairedGateway()
  override suspend fun hasPrivateKey(): Boolean = !vault.getPrivateKeyBase64().isNullOrBlank()
}

class DiagnosticsRunner(
  private val vaultReader: DiagnosticsVaultReader,
  private val probeBackend: DiagnosticsProbeBackend,
) {

  data class ProgressUpdate(
    val checks: List<DiagnosticCheckItem>,
    val detectedError: TunnelError? = null,
    val detectedErrorDetail: String? = null,
    val measuredLatencyMs: Long? = null,
  )

  suspend fun runSequentialChecks(
    telemetry: TunnelTelemetrySnapshot,
    onProgress: (ProgressUpdate) -> Unit,
  ): ProgressUpdate {
    val items = defaultDiagnosticChecks().toMutableList()
    var detectedError: TunnelError? = telemetry.error
    var detectedErrorDetail: String? = telemetry.errorDetail
    var measuredLatencyMs: Long? = null

    fun setCheck(id: DiagnosticCheckId, status: DiagnosticRowStatus, detail: String) {
      val idx = items.indexOfFirst { it.id == id }
      if (idx >= 0) {
        items[idx] = items[idx].copy(status = status, detail = detail)
      }
      onProgress(
        ProgressUpdate(
          checks = items.toList(),
          detectedError = detectedError,
          detectedErrorDetail = detectedErrorDetail,
          measuredLatencyMs = measuredLatencyMs,
        ),
      )
    }

    fun applyOutcome(id: DiagnosticCheckId, outcome: CheckOutcome) {
      if (outcome is CheckOutcome.Fail && outcome.mappedError != null && detectedError == null) {
        detectedError = outcome.mappedError
        detectedErrorDetail = outcome.reason
      }
      if (outcome is CheckOutcome.Pass && outcome.measuredLatencyMs != null) {
        measuredLatencyMs = outcome.measuredLatencyMs
      }
      setCheck(id, outcome.toRowStatus(), outcome.toDetailText())
    }

    val paired = vaultReader.getPairedGateway()
    val hasNetwork = probeBackend.hasPhysicalConnectivity()
    val netType = probeBackend.currentNetworkType()
    val onWifi = probeBackend.isOnWifi()
    val onCellular = probeBackend.isOnCellular()
    val isTunnelConnected = telemetry.state == TunnelConnectionState.CONNECTED

    // 1. Home gateway reachable
    setCheck(
      DiagnosticCheckId.GATEWAY_REACHABLE,
      DiagnosticRowStatus.RUNNING,
      "Checking local network, DNS resolution, UDP path, and gateway /status…",
    )

    var statusProbeResult: GatewayHttpStatusProbe = GatewayHttpStatusProbe.NotAttempted
    val gatewayOutcome: CheckOutcome = when {
      !hasNetwork -> {
        CheckOutcome.Fail(
          reason = "No network at all (both Wi-Fi and mobile data are offline).",
          mappedError = TunnelError.NO_NETWORK,
        )
      }
      paired == null -> {
        CheckOutcome.Fail(
          reason = "Network OK ($netType), but no gateway is paired on this device.",
          mappedError = TunnelError.INVALID_PAIRING,
        )
      }
      else -> {
        val host = NetworkProbeHelper.extractHost(paired.endpoint).orEmpty()
        val port = NetworkProbeHelper.extractPort(paired.endpoint)
        val resolved = withTimeoutOrNull(3000L) {
          probeBackend.resolveEndpoint(paired.endpoint)
        }.orEmpty()

        if (resolved.isEmpty()) {
          CheckOutcome.Fail(
            reason = "Network OK ($netType), but DNS failed to resolve \"$host\".",
            mappedError = TunnelError.GATEWAY_UNREACHABLE,
          )
        } else {
          val liveWg = probeBackend.readWireGuardLiveState(paired.gatewayPublicKey)
          val udpOutcome = withTimeoutOrNull(2500L) {
            probeBackend.probeUdp(resolved.first(), port)
          } ?: UdpProbeOutcome.Unreachable("UDP/$port probe timed out")

          if (onWifi || isTunnelConnected || liveWg.backendUp) {
            statusProbeResult = withTimeoutOrNull(4000L) {
              probeBackend.probeGatewayStatus(paired, isTunnelConnected || liveWg.backendUp)
            } ?: GatewayHttpStatusProbe.Unreachable("HTTPS /status timed out after 4s")
          }

          val httpsAlive = statusProbeResult is GatewayHttpStatusProbe.Ok200 ||
            statusProbeResult is GatewayHttpStatusProbe.AuthRequired401

          when {
            liveWg.backendUp && liveWg.handshakeAgeSeconds != null && liveWg.handshakeAgeSeconds < 180L -> {
              val httpsNote = when (val sp = statusProbeResult) {
                is GatewayHttpStatusProbe.Ok200 -> " · HTTPS /status 200 OK (${sp.rttMs} ms)"
                is GatewayHttpStatusProbe.AuthRequired401 -> " · HTTPS /status reachable (401 auth, ${sp.rttMs} ms)"
                else -> ""
              }
              CheckOutcome.Pass("Network OK ($netType) · DNS & WireGuard handshake active$httpsNote")
            }
            httpsAlive -> {
              val rtt = when (val sp = statusProbeResult) {
                is GatewayHttpStatusProbe.Ok200 -> sp.rttMs
                is GatewayHttpStatusProbe.AuthRequired401 -> sp.rttMs
                else -> 1L
              }
              val udpNote = when (udpOutcome) {
                is UdpProbeOutcome.Reachable -> udpOutcome.detail
                is UdpProbeOutcome.Unreachable -> udpOutcome.reason
              }
              CheckOutcome.Pass("Network OK ($netType) · DNS OK · $udpNote · HTTPS /status responded (${rtt} ms)")
            }
            udpOutcome is UdpProbeOutcome.Unreachable -> {
              val relayLinkUp = if (paired.isRelayEndpoint) {
                val linkPort = paired.relayLinkPort ?: 51821
                (withTimeoutOrNull(2000L) {
                  probeBackend.probeUdp(resolved.first(), linkPort)
                } is UdpProbeOutcome.Reachable)
              } else {
                false
              }
              val err = when {
                relayLinkUp -> TunnelError.HOME_GATEWAY_OFFLINE
                onWifi && statusProbeResult is GatewayHttpStatusProbe.Unreachable -> TunnelError.HOME_ROUTER_OFFLINE
                else -> TunnelError.GATEWAY_UNREACHABLE
              }
              val reason = if (relayLinkUp) {
                "VPS relay is reachable on UDP/${paired.relayLinkPort ?: 51821}, but the home gateway link is offline (${udpOutcome.reason})."
              } else {
                "Network OK ($netType) and DNS resolved, but gateway unreachable: ${udpOutcome.reason}"
              }
              CheckOutcome.Fail(
                reason = reason,
                mappedError = err,
              )
            }
            telemetry.state == TunnelConnectionState.ERROR && telemetry.error == TunnelError.HOME_GATEWAY_OFFLINE -> {
              CheckOutcome.Fail(
                reason = telemetry.errorDetail ?: "Relay reachable, but home gateway link did not respond to WireGuard handshake.",
                mappedError = TunnelError.HOME_GATEWAY_OFFLINE,
              )
            }
            telemetry.state == TunnelConnectionState.ERROR && telemetry.error == TunnelError.CARRIER_BLOCKED -> {
              CheckOutcome.Fail(
                reason = "Network OK ($netType) and DNS resolved, but WireGuard UDP traffic appears blocked by carrier.",
                mappedError = TunnelError.CARRIER_BLOCKED,
              )
            }
            onCellular && !probeBackend.verifyPhysicalInternetOutsideVpn() -> {
              CheckOutcome.Fail(
                reason = "Mobile network connected, but outbound HTTPS failed (no mobile data connectivity).",
                mappedError = TunnelError.NO_NETWORK,
              )
            }
            else -> {
              val unreachable = statusProbeResult as? GatewayHttpStatusProbe.Unreachable
              val extra = if (unreachable != null) {
                " HTTPS /status unreachable: ${unreachable.reason}."
              } else {
                " Tap Connect on Home to test a live WireGuard handshake."
              }
              CheckOutcome.Fail(
                reason = "Network OK ($netType) and DNS resolved, but gateway reachability not confirmed.$extra",
                mappedError = when {
                  paired.isRelayEndpoint -> TunnelError.HOME_GATEWAY_OFFLINE
                  onWifi -> TunnelError.HOME_ROUTER_OFFLINE
                  else -> TunnelError.GATEWAY_UNREACHABLE
                },
              )
            }
          }
        }
      }
    }
    applyOutcome(DiagnosticCheckId.GATEWAY_REACHABLE, gatewayOutcome)

    // Short-circuit hardware/network offline cases cleanly while keeping local metrics honest
    if (!hasNetwork || paired == null) {
      val skipReason = if (!hasNetwork) {
        "Skipped: device has no active Wi-Fi or mobile data."
      } else {
        "Skipped: complete gateway pairing first."
      }
      applyOutcome(DiagnosticCheckId.RELAY_PATH, CheckOutcome.Skipped(skipReason))
      applyOutcome(DiagnosticCheckId.AUTHENTICATION_OK, CheckOutcome.Skipped(skipReason))
      applyOutcome(DiagnosticCheckId.TUNNEL_ESTABLISHED, CheckOutcome.Skipped(skipReason))
      applyOutcome(DiagnosticCheckId.INTERNET_VERIFIED, CheckOutcome.Skipped(skipReason))
      applyOutcome(
        DiagnosticCheckId.ROUTING_MODE,
        CheckOutcome.Skipped("Disconnected — traffic uses normal device routing"),
      )
      applyOutcome(
        DiagnosticCheckId.MOBILE_DATA_USAGE,
        buildDataUsageOutcome(telemetry),
      )
      applyOutcome(DiagnosticCheckId.HOME_INTERNET_STATUS, CheckOutcome.Skipped(skipReason))
      applyOutcome(DiagnosticCheckId.CONNECTION_LATENCY, CheckOutcome.Skipped(skipReason))
      return ProgressUpdate(
        checks = items.toList(),
        detectedError = detectedError,
        detectedErrorDetail = detectedErrorDetail,
        measuredLatencyMs = measuredLatencyMs,
      )
    }

    // 1b. Relay path disclosure (Endpoint is a relay: yes/no)
    val relayPathOutcome = if (paired.isRelayEndpoint) {
      CheckOutcome.Pass("Endpoint is a relay: Yes (${paired.endpoint} · link UDP/${paired.relayLinkPort ?: 51821})")
    } else {
      CheckOutcome.Pass("Endpoint is a relay: No (direct home endpoint ${paired.endpoint})")
    }
    applyOutcome(DiagnosticCheckId.RELAY_PATH, relayPathOutcome)

    // 2. Authentication successful (WireGuard handshake confirmed)
    setCheck(
      DiagnosticCheckId.AUTHENTICATION_OK,
      DiagnosticRowStatus.RUNNING,
      "Checking Keystore WireGuard keys and live peer handshake…",
    )
    val privKeyOk = vaultReader.hasPrivateKey()
    val pubKeyValid = runCatching { Key.fromBase64(paired.gatewayPublicKey.trim()) }.isSuccess
    val liveWg = probeBackend.readWireGuardLiveState(paired.gatewayPublicKey)

    val authOutcome = when {
      !privKeyOk || !pubKeyValid -> {
        CheckOutcome.Fail(
          reason = "Missing or invalid WireGuard keypair in Android Keystore.",
          mappedError = TunnelError.AUTH_FAILED,
        )
      }
      telemetry.state == TunnelConnectionState.ERROR && telemetry.error == TunnelError.AUTH_FAILED -> {
        CheckOutcome.Fail(
          reason = telemetry.errorDetail ?: TunnelError.AUTH_FAILED.likelyCause,
          mappedError = TunnelError.AUTH_FAILED,
        )
      }
      telemetry.state == TunnelConnectionState.ERROR && telemetry.error == TunnelError.HOME_GATEWAY_OFFLINE -> {
        CheckOutcome.Fail(
          reason = telemetry.errorDetail ?: TunnelError.HOME_GATEWAY_OFFLINE.likelyCause,
          mappedError = TunnelError.HOME_GATEWAY_OFFLINE,
        )
      }
      telemetry.state == TunnelConnectionState.ERROR && telemetry.error == TunnelError.CARRIER_BLOCKED -> {
        CheckOutcome.Fail(
          reason = "No WireGuard handshake reply — carrier appears to drop UDP packets.",
          mappedError = TunnelError.CARRIER_BLOCKED,
        )
      }
      telemetry.state == TunnelConnectionState.ERROR && telemetry.error == TunnelError.TUNNEL_TIMEOUT -> {
        CheckOutcome.Fail(
          reason = "WireGuard handshake timed out before gateway responded.",
          mappedError = TunnelError.TUNNEL_TIMEOUT,
        )
      }
      liveWg.backendUp && liveWg.handshakeAgeSeconds != null && liveWg.handshakeAgeSeconds < 180L -> {
        CheckOutcome.Pass("WireGuard handshake confirmed (${liveWg.handshakeAgeSeconds}s ago)")
      }
      else -> {
        CheckOutcome.Skipped("Tunnel disconnected — tap Connect on Home to verify live WireGuard handshake.")
      }
    }
    applyOutcome(DiagnosticCheckId.AUTHENTICATION_OK, authOutcome)

    // 3. Tunnel established
    setCheck(
      DiagnosticCheckId.TUNNEL_ESTABLISHED,
      DiagnosticRowStatus.RUNNING,
      "Inspecting GoBackend WireGuard tunnel interface…",
    )
    val tunnelEstablished = liveWg.backendUp && isTunnelConnected
    val tunnelOutcome = when {
      tunnelEstablished -> {
        CheckOutcome.Pass("Interface homelink0 UP · Tunnel IP ${paired.tunnelIp}")
      }
      telemetry.state == TunnelConnectionState.ERROR -> {
        val err = telemetry.error ?: TunnelError.TUNNEL_TIMEOUT
        CheckOutcome.Fail(
          reason = telemetry.errorDetail ?: err.likelyCause,
          mappedError = err,
        )
      }
      else -> {
        CheckOutcome.Skipped("Tunnel is disconnected (interface down).")
      }
    }
    applyOutcome(DiagnosticCheckId.TUNNEL_ESTABLISHED, tunnelOutcome)

    // 4. Internet connectivity verified (through the tunnel)
    setCheck(
      DiagnosticCheckId.INTERNET_VERIFIED,
      DiagnosticRowStatus.RUNNING,
      "Probing HTTPS generate_204 through active tunnel…",
    )
    val internetOutcome = if (tunnelEstablished) {
      val (ok, rttMs) = withTimeoutOrNull(5500L) {
        probeBackend.verifyInternetThroughTunnel()
      } ?: (false to null)
      if (ok) {
        CheckOutcome.Pass("HTTPS generate_204 passed through home tunnel (${rttMs ?: 0} ms)")
      } else {
        CheckOutcome.Fail(
          reason = "Tunnel handshake is UP, but HTTPS generate_204 failed through home gateway.",
          mappedError = TunnelError.INTERNET_CHECK_FAILED,
        )
      }
    } else {
      CheckOutcome.Skipped("Skipped: tunnel is not established.")
    }
    applyOutcome(DiagnosticCheckId.INTERNET_VERIFIED, internetOutcome)

    // 5. Current routing mode (full tunnel / disconnected)
    val routingOutcome = if (tunnelEstablished) {
      CheckOutcome.Pass("Full tunnel (AllowedIPs: 0.0.0.0/0, ::/0)")
    } else {
      CheckOutcome.Skipped("Disconnected (traffic not routed through home)")
    }
    applyOutcome(DiagnosticCheckId.ROUTING_MODE, routingOutcome)

    // 6. Mobile data usage (tunnel overhead vs routed traffic, separate)
    applyOutcome(DiagnosticCheckId.MOBILE_DATA_USAGE, buildDataUsageOutcome(telemetry))

    // 7. Home internet status (reported by gateway via /status)
    setCheck(
      DiagnosticCheckId.HOME_INTERNET_STATUS,
      DiagnosticRowStatus.RUNNING,
      "Querying home gateway /status endpoint…",
    )
    if (statusProbeResult is GatewayHttpStatusProbe.NotAttempted && (onWifi || tunnelEstablished)) {
      statusProbeResult = withTimeoutOrNull(4000L) {
        probeBackend.probeGatewayStatus(paired, tunnelEstablished)
      } ?: GatewayHttpStatusProbe.Unreachable("HTTPS /status timed out after 4s")
    }
    val homeInternetOutcome = when (val sp = statusProbeResult) {
      is GatewayHttpStatusProbe.Ok200 -> {
        val r = sp.report
        CheckOutcome.Pass(
          "${r.gatewayName} (${r.interfaceName}) · uptime ${formatDuration(r.uptimeSeconds)} · " +
            "${r.connectedPeers}/${r.activePeers} peers connected",
        )
      }
      is GatewayHttpStatusProbe.AuthRequired401 -> {
        CheckOutcome.Skipped(
          "Gateway /status responded HTTP 401 (${sp.rttMs} ms) — admin bearer token not stored on phone.",
        )
      }
      is GatewayHttpStatusProbe.HttpError -> {
        CheckOutcome.Fail(
          reason = "Gateway /status returned HTTP ${sp.code}.",
          mappedError = TunnelError.HOME_ROUTER_OFFLINE,
        )
      }
      is GatewayHttpStatusProbe.Unreachable -> {
        CheckOutcome.Fail(
          reason = "Gateway /status unreachable: ${sp.reason}",
          mappedError = TunnelError.HOME_ROUTER_OFFLINE,
        )
      }
      GatewayHttpStatusProbe.NotAttempted -> {
        CheckOutcome.Skipped("Connect on home Wi-Fi or bring up the VPN tunnel to query /status.")
      }
    }
    applyOutcome(DiagnosticCheckId.HOME_INTERNET_STATUS, homeInternetOutcome)

    // 8. Connection latency (ms, with sparkline history)
    setCheck(
      DiagnosticCheckId.CONNECTION_LATENCY,
      DiagnosticRowStatus.RUNNING,
      "Measuring round-trip latency to home gateway…",
    )
    val latencyOutcome = if (tunnelEstablished) {
      val rtt = withTimeoutOrNull(2500L) {
        probeBackend.measureTunnelGatewayLatency(paired.tunnelIp)
      }
      if (rtt != null) {
        TunnelRepository.recordLatencySample(rtt)
        CheckOutcome.Pass("$rtt ms round-trip to gateway tunnel IP", measuredLatencyMs = rtt)
      } else {
        CheckOutcome.Fail("Gateway tunnel IP did not respond to RTT probe.")
      }
    } else if (statusProbeResult is GatewayHttpStatusProbe.Ok200 || statusProbeResult is GatewayHttpStatusProbe.AuthRequired401) {
      val lanRtt = when (val sp = statusProbeResult) {
        is GatewayHttpStatusProbe.Ok200 -> sp.rttMs
        is GatewayHttpStatusProbe.AuthRequired401 -> sp.rttMs
        else -> 0L
      }
      TunnelRepository.recordLatencySample(lanRtt)
      CheckOutcome.Pass("$lanRtt ms over home LAN", measuredLatencyMs = lanRtt)
    } else {
      CheckOutcome.Skipped("No active tunnel or LAN session to measure latency.")
    }
    applyOutcome(DiagnosticCheckId.CONNECTION_LATENCY, latencyOutcome)

    return ProgressUpdate(
      checks = items.toList(),
      detectedError = detectedError,
      detectedErrorDetail = detectedErrorDetail,
      measuredLatencyMs = measuredLatencyMs,
    )
  }

  private fun buildDataUsageOutcome(telemetry: TunnelTelemetrySnapshot): CheckOutcome {
    val routed = telemetry.routedBytes
    val overhead = telemetry.overheadBytes
    return if (routed + overhead > 0L) {
      CheckOutcome.Pass(
        "Routed: ${formatBytes(routed)} (RX ${formatBytes(telemetry.rxBytes)} / TX ${formatBytes(telemetry.txBytes)}) · " +
          "Tunnel overhead: ${formatBytes(overhead)}",
      )
    } else {
      CheckOutcome.Skipped("Routed: 0 B · Tunnel overhead: 0 B (no active tunnel traffic)")
    }
  }
}
