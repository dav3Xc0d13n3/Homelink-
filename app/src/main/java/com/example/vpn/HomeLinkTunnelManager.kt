package com.example.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.example.lowdata.AccountingNetworkKind
import com.example.lowdata.DataAccountingStore
import com.example.lowdata.KeepalivePreset
import com.example.lowdata.LowDataSettingsStore
import com.example.lowdata.toWireGuardRuntimePlan
import com.example.pairing.PairedGatewayConfig
import com.example.security.KeystoreSecureVault
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.InetNetwork
import com.wireguard.config.Interface
import com.wireguard.config.Peer
import com.wireguard.crypto.Key
import com.wireguard.crypto.KeyPair
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

object TunnelPreferences {
  private const val PREFS_NAME = "homelink_vpn_prefs"
  private const val KEY_KEEPALIVE = "keepalive_seconds"
  private const val KEY_RECONNECT_NET_ONLY = "reconnect_net_change_only"

  fun getKeepaliveSeconds(context: Context): Int {
    val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getInt(KEY_KEEPALIVE, 120)
    return if (raw <= 0) 0 else raw.coerceIn(10, 600)
  }

  fun setKeepaliveSeconds(context: Context, seconds: Int) {
    val normalized = if (seconds <= 0) 0 else seconds.coerceIn(10, 600)
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putInt(KEY_KEEPALIVE, normalized)
      .apply()
  }

  fun isReconnectOnNetworkChangeOnly(context: Context): Boolean {
    return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getBoolean(KEY_RECONNECT_NET_ONLY, true)
  }

  fun setReconnectOnNetworkChangeOnly(context: Context, enabled: Boolean) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putBoolean(KEY_RECONNECT_NET_ONLY, enabled)
      .apply()
  }
}

object TunnelRepository {
  private const val MAX_LATENCY_HISTORY = 20

  private val _telemetry = MutableStateFlow(TunnelTelemetrySnapshot())
  val telemetry: StateFlow<TunnelTelemetrySnapshot> = _telemetry.asStateFlow()

  @Volatile
  var isTelemetryScreenVisible: Boolean = false
    private set

  fun setTelemetryScreenVisible(visible: Boolean) {
    isTelemetryScreenVisible = visible
  }

  internal fun update(transform: (TunnelTelemetrySnapshot) -> TunnelTelemetrySnapshot) {
    _telemetry.update(transform)
  }

  fun recordLatencySample(latencyMs: Long) {
    val bounded = latencyMs.coerceAtLeast(1L)
    _telemetry.update { current ->
      val nextHistory = (current.latencyHistoryMs + bounded).takeLast(MAX_LATENCY_HISTORY)
      current.copy(
        latencyMs = bounded,
        latencyHistoryMs = nextHistory,
      )
    }
  }

  fun syncPreferences(context: Context) {
    val lowDataConfig = LowDataSettingsStore.load(context)
    val plan = lowDataConfig.toWireGuardRuntimePlan()
    TunnelPreferences.setKeepaliveSeconds(context, plan.effectiveKeepaliveSeconds.coerceIn(0, 600))
    TunnelPreferences.setReconnectOnNetworkChangeOnly(context, plan.autoReconnectOnNetworkChange)
    _telemetry.update {
      it.copy(
        keepaliveSeconds = plan.effectiveKeepaliveSeconds,
        reconnectOnNetworkChangeOnly = plan.autoReconnectOnNetworkChange,
      )
    }
  }

  fun updateKeepalivePreference(context: Context, seconds: Int) {
    val clamped = seconds.coerceIn(25, 300)
    TunnelPreferences.setKeepaliveSeconds(context, clamped)
    LowDataSettingsStore.update(context) { cfg ->
      val preset = when (clamped) {
        25 -> KeepalivePreset.SEC_25
        60 -> KeepalivePreset.SEC_60
        120 -> KeepalivePreset.SEC_120
        else -> KeepalivePreset.CUSTOM
      }
      cfg.copy(
        keepalivePreset = preset,
        customKeepaliveSeconds = clamped,
      )
    }
    _telemetry.update { it.copy(keepaliveSeconds = clamped) }
  }

  fun updateReconnectOnNetworkChangeOnly(context: Context, enabled: Boolean) {
    TunnelPreferences.setReconnectOnNetworkChangeOnly(context, enabled)
    LowDataSettingsStore.update(context) { it.copy(autoReconnectOnNetworkChange = enabled) }
    _telemetry.update { it.copy(reconnectOnNetworkChangeOnly = enabled) }
  }

  internal fun resetToIdle(
    networkType: String,
    alwaysOn: Boolean,
    lockdown: Boolean,
    pausedForScreenOff: Boolean = false,
    statusNote: String? = null,
  ) {
    val current = _telemetry.value
    _telemetry.value = TunnelTelemetrySnapshot(
      state = TunnelConnectionState.IDLE,
      networkType = networkType,
      isAlwaysOn = alwaysOn,
      isLockdownEnabled = lockdown,
      latencyHistoryMs = current.latencyHistoryMs,
      keepaliveSeconds = current.keepaliveSeconds,
      reconnectOnNetworkChangeOnly = current.reconnectOnNetworkChangeOnly,
      isPausedForScreenOff = pausedForScreenOff,
      statusNote = statusNote,
    )
  }
}

class HomeLinkTunnel(
  private val onSystemDown: () -> Unit,
) : Tunnel {
  @Volatile
  var currentBackendState: Tunnel.State = Tunnel.State.DOWN
    private set

  override fun getName(): String = "homelink0"

  override fun onStateChange(newState: Tunnel.State) {
    val previous = currentBackendState
    currentBackendState = newState
    if (previous == Tunnel.State.UP && newState == Tunnel.State.DOWN) {
      onSystemDown()
    }
  }
}

object WireGuardConfigBuilder {

  suspend fun buildFromVault(
    vault: KeystoreSecureVault,
    paired: PairedGatewayConfig,
    keepaliveSeconds: Int = 120,
  ): Result<Pair<Config, Key>> = withContext(Dispatchers.IO) {
    runCatching {
      val privateKeyB64 = vault.getPrivateKeyBase64()
        ?: throw IllegalStateException("Missing WireGuard private key in Keystore")

      val privateKey = Key.fromBase64(privateKeyB64)
      val keyPair = KeyPair(privateKey)

      val ifaceBuilder = Interface.Builder()
        .setKeyPair(keyPair)
        .addAddress(InetNetwork.parse(paired.tunnelIp))
        .setMtu(1280)

      val dnsList = paired.dnsServers.ifEmpty { listOf("1.1.1.1") }
      dnsList.forEach { dns ->
        val cleaned = dns.trim()
        if (cleaned.isNotEmpty()) {
          ifaceBuilder.addDnsServer(InetAddress.getByName(cleaned))
        }
      }

      val gatewayPubKey = Key.fromBase64(paired.gatewayPublicKey.trim())
      val peerBuilder = Peer.Builder()
        .setPublicKey(gatewayPubKey)
        .parseEndpoint(paired.endpoint.trim())
        .parseAllowedIPs("0.0.0.0/0, ::/0")
      if (keepaliveSeconds > 0) {
        peerBuilder.setPersistentKeepalive(keepaliveSeconds.coerceIn(10, 600))
      }
      val peer = peerBuilder.build()

      val config = Config.Builder()
        .setInterface(ifaceBuilder.build())
        .addPeer(peer)
        .build()

      config to gatewayPubKey
    }
  }
}

sealed class UdpProbeOutcome {
  data class Reachable(val detail: String, val rttMs: Long) : UdpProbeOutcome()
  data class Unreachable(val reason: String) : UdpProbeOutcome()
}

object NetworkProbeHelper {

  private val httpClient = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(5, TimeUnit.SECONDS)
    .writeTimeout(5, TimeUnit.SECONDS)
    .followRedirects(false)
    .build()

  fun currentNetworkType(context: Context): String {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val active = cm.activeNetwork ?: return "Offline"
    val caps = cm.getNetworkCapabilities(active) ?: return "Offline"
    val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    if (!hasInternet) return "Offline"

    return when {
      caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
      caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
      caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
      caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> {
        @Suppress("DEPRECATION")
        val all = cm.allNetworks
        var underlying = "VPN Active"
        for (net in all) {
          val nc = cm.getNetworkCapabilities(net) ?: continue
          if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
          if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            underlying = "Wi-Fi"
            break
          } else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            underlying = "Mobile Data"
            break
          }
        }
        underlying
      }
      else -> "Online"
    }
  }

  fun isOnWifi(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    @Suppress("DEPRECATION")
    for (net in cm.allNetworks) {
      val caps = cm.getNetworkCapabilities(net) ?: continue
      if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
      if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
      ) {
        return true
      }
    }
    return false
  }

  fun isOnCellular(context: Context): Boolean {
    return currentNetworkType(context).equals("Mobile Data", ignoreCase = true)
  }

  fun accountingNetworkKind(context: Context): AccountingNetworkKind {
    return if (isOnCellular(context)) AccountingNetworkKind.MOBILE else AccountingNetworkKind.WIFI
  }

  fun hasPhysicalConnectivity(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    @Suppress("DEPRECATION")
    val networks = cm.allNetworks
    for (network in networks) {
      val caps = cm.getNetworkCapabilities(network) ?: continue
      if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
      if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
        return true
      }
    }
    val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
    return activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
  }

  fun findUnderlyingPhysicalNetwork(context: Context): Network? {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    @Suppress("DEPRECATION")
    val networks = cm.allNetworks
    for (network in networks) {
      val caps = cm.getNetworkCapabilities(network) ?: continue
      if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
      if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
        return network
      }
    }
    return null
  }

  suspend fun canResolveEndpoint(endpoint: String): Boolean = withContext(Dispatchers.IO) {
    resolveEndpointAddresses(endpoint).isNotEmpty()
  }

  suspend fun resolveEndpointAddresses(endpoint: String): List<InetAddress> = withContext(Dispatchers.IO) {
    val host = extractHost(endpoint) ?: return@withContext emptyList()
    runCatching {
      InetAddress.getAllByName(host).toList()
    }.getOrDefault(emptyList())
  }

  suspend fun probeUdpEndpoint(address: InetAddress, port: Int): UdpProbeOutcome = withContext(Dispatchers.IO) {
    val startNs = System.nanoTime()
    runCatching {
      DatagramSocket().use { socket ->
        socket.soTimeout = 1500
        socket.connect(address, port)
        // Send 1-byte non-handshake UDP probe packet; WireGuard silently drops malformed packets,
        // whereas closed ports/firewalls return ICMP Port Unreachable (PortUnreachableException).
        val probe = byteArrayOf(0x00)
        socket.send(DatagramPacket(probe, probe.size))
        val recvBuf = ByteArray(16)
        try {
          socket.receive(DatagramPacket(recvBuf, recvBuf.size))
        } catch (_: SocketTimeoutException) {
          // Expected when WireGuard silently discards non-handshake probe without ICMP error
        }
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        UdpProbeOutcome.Reachable(
          detail = "UDP/$port socket open (no ICMP unreachable)",
          rttMs = elapsedMs,
        )
      }
    }.getOrElse { ex ->
      when (ex) {
        is PortUnreachableException -> UdpProbeOutcome.Unreachable(
          "ICMP Port Unreachable on UDP/$port (gateway down or port forward closed)",
        )
        else -> UdpProbeOutcome.Unreachable(
          ex.message ?: "UDP/$port probe error",
        )
      }
    }
  }

  suspend fun verifyInternetThroughTunnel(context: Context? = null): Boolean = withContext(Dispatchers.IO) {
    val request = Request.Builder()
      .url("https://connectivitycheck.gstatic.com/generate_204")
      .header("Cache-Control", "no-cache")
      .build()

    runCatching {
      httpClient.newCall(request).execute().use { response ->
        if (context != null) {
          val estimatedHttpControlBytes = 560L + response.headers.byteCount()
          DataAccountingStore.recordApiControlCall(
            context = context,
            networkKind = accountingNetworkKind(context),
            estimatedControlBytes = estimatedHttpControlBytes,
          )
        }
        response.code == 204 || response.code == 200
      }
    }.getOrDefault(false)
  }

  suspend fun verifyPhysicalInternetBypassingVpn(context: Context): Boolean = withContext(Dispatchers.IO) {
    val physicalNet = findUnderlyingPhysicalNetwork(context) ?: return@withContext false
    val client = OkHttpClient.Builder()
      .socketFactory(physicalNet.socketFactory)
      .connectTimeout(4, TimeUnit.SECONDS)
      .readTimeout(4, TimeUnit.SECONDS)
      .followRedirects(false)
      .build()

    val request = Request.Builder()
      .url("https://connectivitycheck.gstatic.com/generate_204")
      .header("Cache-Control", "no-cache")
      .build()

    runCatching {
      client.newCall(request).execute().use { response ->
        response.code == 204 || response.code == 200
      }
    }.getOrDefault(false)
  }

  suspend fun measureGatewayLatencyMs(tunnelIpCidr: String): Long? = withContext(Dispatchers.IO) {
    val gwHost = deriveGatewayTunnelIp(tunnelIpCidr) ?: return@withContext null
    val startNs = System.nanoTime()
    val reachable = runCatching {
      InetAddress.getByName(gwHost).isReachable(1200)
    }.getOrDefault(false)
    if (reachable) {
      return@withContext ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
    }

    val tcpStart = System.nanoTime()
    val tcpAlive = runCatching {
      Socket().use { sock ->
        sock.connect(InetSocketAddress(gwHost, 8443), 1200)
      }
      true
    }.getOrElse { ex ->
      ex.message?.contains("ECONNREFUSED", ignoreCase = true) == true
    }
    if (tcpAlive) {
      ((System.nanoTime() - tcpStart) / 1_000_000L).coerceAtLeast(1L)
    } else {
      null
    }
  }

  fun deriveGatewayTunnelIp(tunnelIpCidr: String): String? {
    val ipOnly = tunnelIpCidr.substringBefore('/').trim()
    val parts = ipOnly.split('.')
    if (parts.size != 4) return null
    return "${parts[0]}.${parts[1]}.${parts[2]}.1"
  }

  fun extractHost(endpoint: String): String? {
    val trimmed = endpoint.trim()
    if (trimmed.startsWith("[")) {
      val endBracket = trimmed.indexOf(']')
      return if (endBracket > 1) trimmed.substring(1, endBracket) else null
    }
    val idx = trimmed.lastIndexOf(':')
    return if (idx > 0) trimmed.substring(0, idx) else trimmed.ifBlank { null }
  }

  fun extractPort(endpoint: String, defaultPort: Int = 51820): Int {
    val trimmed = endpoint.trim()
    val idx = trimmed.lastIndexOf(':')
    if (idx <= 0 || idx >= trimmed.length - 1) return defaultPort
    return trimmed.substring(idx + 1).toIntOrNull() ?: defaultPort
  }
}

object GoBackendHolder {
  @Volatile
  private var instance: GoBackend? = null

  @Volatile
  var activeTunnel: HomeLinkTunnel? = null

  fun get(context: Context): GoBackend {
    return instance ?: synchronized(this) {
      instance ?: GoBackend(context.applicationContext).also { instance = it }
    }
  }
}
