package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.lowdata.DataAccountingStore
import com.example.lowdata.LowDataSettingsStore
import com.example.lowdata.TrafficAccountingCalculator
import com.example.lowdata.toWireGuardRuntimePlan
import com.example.pairing.PairedGatewayConfig
import com.example.security.KeystoreSecureVault
import com.example.ui.preview.formatBytes
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.crypto.Key
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HomeLinkVpnService : Service() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private lateinit var vault: KeystoreSecureVault
  private lateinit var goBackend: GoBackend
  private lateinit var connectivityManager: ConnectivityManager

  private var activeTunnel: HomeLinkTunnel? = null
  private var activeGatewayPubKey: Key? = null
  private var activeConfig: PairedGatewayConfig? = null

  private var connectJob: Job? = null
  private var statsJob: Job? = null
  private var reconnectJob: Job? = null
  private var screenOffPauseJob: Job? = null
  private var networkCallback: ConnectivityManager.NetworkCallback? = null

  @Volatile
  private var userInitiatedDisconnect = false
  @Volatile
  private var pausedByScreenOff = false
  @Volatile
  private var waitingForWifiResume = false

  private var connectedSinceEpochMs: Long = 0L
  private var lastKnownNetworkHandle: Long? = null

  private val screenStateReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      when (intent?.action) {
        Intent.ACTION_SCREEN_OFF -> handleScreenOff()
        Intent.ACTION_SCREEN_ON -> handleScreenOn()
      }
    }
  }

  override fun onCreate() {
    super.onCreate()
    ensureNotificationChannel(this)
    vault = KeystoreSecureVault(applicationContext)
    goBackend = GoBackendHolder.get(applicationContext)
    connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    LowDataSettingsStore.load(applicationContext)
    DataAccountingStore.load(applicationContext)
    TunnelRepository.syncPreferences(applicationContext)

    val screenFilter = IntentFilter().apply {
      addAction(Intent.ACTION_SCREEN_OFF)
      addAction(Intent.ACTION_SCREEN_ON)
    }
    ContextCompat.registerReceiver(
      this,
      screenStateReceiver,
      screenFilter,
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_DISCONNECT -> {
        disconnectAndStop(userRequested = true)
        return START_NOT_STICKY
      }
      ACTION_CONNECT, ACTION_ALWAYS_ON -> {
        setDesiredActive(true)
        promoteToForeground("Preparing WireGuard tunnel…")
        startConnectFlow(reconnectAttempt = 0)
        return START_STICKY
      }
      null -> {
        if (isDesiredActive()) {
          promoteToForeground("Restoring HomeLink tunnel…")
          startConnectFlow(reconnectAttempt = 0)
          return START_STICKY
        }
        stopSelf()
        return START_NOT_STICKY
      }
      else -> return START_NOT_STICKY
    }
  }

  private fun startConnectFlow(reconnectAttempt: Int) {
    connectJob?.cancel()
    statsJob?.cancel()
    screenOffPauseJob?.cancel()
    userInitiatedDisconnect = false
    pausedByScreenOff = false
    waitingForWifiResume = false

    if (reconnectAttempt == 0) {
      DataAccountingStore.startNewSession(applicationContext)
    }

    connectJob = serviceScope.launch {
      val lowDataConfig = LowDataSettingsStore.load(applicationContext)
      val plan = lowDataConfig.toWireGuardRuntimePlan()
      TunnelRepository.syncPreferences(applicationContext)

      val (alwaysOn, lockdown) = readAlwaysOnFlags()
      val netLabel = NetworkProbeHelper.currentNetworkType(applicationContext)

      if (VpnService.prepare(applicationContext) != null) {
        failAndTearDown(
          error = TunnelError.VPN_PERMISSION_DENIED,
          detail = "VPN permission must be granted before starting tunnel.",
        )
        return@launch
      }

      // 1. CHECKING_GATEWAY
      TunnelRepository.update {
        it.copy(
          state = TunnelConnectionState.CHECKING_GATEWAY,
          error = null,
          errorDetail = null,
          isPausedForScreenOff = false,
          statusNote = null,
          networkType = netLabel,
          isAlwaysOn = alwaysOn,
          isLockdownEnabled = lockdown,
          reconnectAttempt = reconnectAttempt,
          keepaliveSeconds = plan.effectiveKeepaliveSeconds,
          reconnectOnNetworkChangeOnly = plan.autoReconnectOnNetworkChange,
        )
      }
      updateNotification("Checking home gateway…")

      if (!NetworkProbeHelper.hasPhysicalConnectivity(applicationContext)) {
        failAndTearDown(
          error = TunnelError.NO_NETWORK,
          detail = "No active Wi-Fi or cellular data link.",
        )
        return@launch
      }

      if (!plan.allowMobileTransport && NetworkProbeHelper.isOnCellular(applicationContext)) {
        failAndTearDown(
          error = TunnelError.NO_NETWORK,
          detail = if (plan.wifiOnly) {
            "Wi-Fi only mode is enabled in Low Data Connect."
          } else {
            "Mobile data is disallowed by Low Data Connect settings."
          },
        )
        return@launch
      }

      val paired = vault.getPairedGateway()
      if (paired == null) {
        failAndTearDown(
          error = TunnelError.INVALID_PAIRING,
          detail = "No paired home gateway found in Keystore. Complete pairing on home Wi-Fi first.",
        )
        return@launch
      }

      val built = WireGuardConfigBuilder.buildFromVault(
        vault = vault,
        paired = paired,
        keepaliveSeconds = plan.effectiveKeepaliveSeconds,
      )
      if (built.isFailure) {
        failAndTearDown(
          error = TunnelError.AUTH_FAILED,
          detail = built.exceptionOrNull()?.message,
        )
        return@launch
      }

      val (wgConfig, gatewayKey) = built.getOrThrow()
      activeGatewayPubKey = gatewayKey
      activeConfig = paired

      val resolvable = NetworkProbeHelper.canResolveEndpoint(paired.endpoint)
      if (!resolvable) {
        failAndTearDown(
          error = TunnelError.GATEWAY_UNREACHABLE,
          detail = "DNS resolution failed for ${paired.endpoint}.",
        )
        return@launch
      }

      val tunnel = ensureTunnelHandle()
      val handshakeBaselineMs = System.currentTimeMillis() - 1000L

      val startedOk = withContext(Dispatchers.IO) {
        runCatching {
          if (goBackend.getState(tunnel) == Tunnel.State.UP) {
            goBackend.setState(tunnel, Tunnel.State.DOWN, null)
          }
          goBackend.setState(tunnel, Tunnel.State.UP, wgConfig)
        }
      }

      if (startedOk.isFailure) {
        failAndTearDown(
          error = TunnelError.GATEWAY_UNREACHABLE,
          detail = startedOk.exceptionOrNull()?.message ?: "Failed to bring up WireGuard interface.",
        )
        return@launch
      }

      registerUnderlyingNetworkCallback()

      // 2. HANDSHAKING — require a confirmed recent handshake from WireGuard stats
      TunnelRepository.update {
        it.copy(state = TunnelConnectionState.HANDSHAKING)
      }
      updateNotification("Handshaking with ${paired.gatewayName}…")

      val handshakeSuccess = waitForWireGuardHandshake(
        tunnel = tunnel,
        gatewayKey = gatewayKey,
        baselineEpochMs = handshakeBaselineMs,
        timeoutMs = HANDSHAKE_TIMEOUT_MS,
      )

      if (!handshakeSuccess) {
        val relayReachableButGatewayDown = if (paired.isRelayEndpoint) {
          val relayAddrs = NetworkProbeHelper.resolveEndpointAddresses(paired.endpoint)
          val linkPort = paired.relayLinkPort ?: 51821
          relayAddrs.firstOrNull()?.let { addr ->
            NetworkProbeHelper.probeUdpEndpoint(addr, linkPort) is UdpProbeOutcome.Reachable
          } == true
        } else {
          false
        }

        val cellularCarrierBlock = NetworkProbeHelper.isOnCellular(applicationContext) &&
          NetworkProbeHelper.verifyPhysicalInternetBypassingVpn(applicationContext)
        when {
          relayReachableButGatewayDown -> {
            failAndTearDown(
              error = TunnelError.HOME_GATEWAY_OFFLINE,
              detail = "VPS relay (${paired.endpoint}) is reachable on UDP/${paired.relayLinkPort ?: 51821}, but home gateway did not respond to WireGuard handshake within 10s.",
            )
          }
          cellularCarrierBlock -> {
            failAndTearDown(
              error = TunnelError.CARRIER_BLOCKED,
              detail = "Mobile data HTTPS is online, but WireGuard UDP handshake to ${paired.endpoint} received no reply after 10s.",
            )
          }
          else -> {
            failAndTearDown(
              error = TunnelError.TUNNEL_TIMEOUT,
              detail = "No WireGuard handshake response from ${paired.endpoint} within 10s.",
            )
          }
        }
        return@launch
      }

      // Record WireGuard handshake control bytes under current transport (Tunnel data)
      val initialNetKind = NetworkProbeHelper.accountingNetworkKind(applicationContext)
      DataAccountingStore.recordTrafficDelta(
        context = applicationContext,
        networkKind = initialNetKind,
        deltaRoutedBytes = 0L,
        deltaTunnelControlBytes = TrafficAccountingCalculator.WIREGUARD_HANDSHAKE_BYTES,
      )

      // 3. VERIFYING_INTERNET — single HTTPS generate_204 probe per connect (not periodic)
      TunnelRepository.update {
        it.copy(state = TunnelConnectionState.VERIFYING_INTERNET)
      }
      updateNotification("Verifying internet through home…")

      val internetOK = NetworkProbeHelper.verifyInternetThroughTunnel(applicationContext)
      if (!internetOK) {
        failAndTearDown(
          error = TunnelError.INTERNET_CHECK_FAILED,
          detail = "HTTPS generate_204 probe failed over tunnel.",
        )
        return@launch
      }

      // 4. CONNECTED — only reached after BOTH handshake & internet verification succeed!
      connectedSinceEpochMs = System.currentTimeMillis()
      val initialLatency = if (TunnelRepository.isTelemetryScreenVisible) {
        NetworkProbeHelper.measureGatewayLatencyMs(paired.tunnelIp)
      } else {
        null
      }
      val sessionTunnelData = DataAccountingStore.load(applicationContext).session.totalTunnelDataBytes

      TunnelRepository.update {
        val nextHistory = if (initialLatency != null) {
          (it.latencyHistoryMs + initialLatency).takeLast(20)
        } else {
          it.latencyHistoryMs
        }
        it.copy(
          state = TunnelConnectionState.CONNECTED,
          error = null,
          errorDetail = null,
          isPausedForScreenOff = false,
          statusNote = null,
          durationSeconds = 0L,
          overheadBytes = sessionTunnelData,
          latencyMs = initialLatency,
          latencyHistoryMs = nextHistory,
          networkType = NetworkProbeHelper.currentNetworkType(applicationContext),
          isAlwaysOn = alwaysOn,
          isLockdownEnabled = lockdown,
          reconnectAttempt = 0,
          keepaliveSeconds = plan.effectiveKeepaliveSeconds,
          reconnectOnNetworkChangeOnly = plan.autoReconnectOnNetworkChange,
        )
      }
      updateNotification("Connected · ${paired.gatewayName}")
      startLiveStatsLoop(tunnel, gatewayKey, paired)
    }
  }

  private suspend fun waitForWireGuardHandshake(
    tunnel: HomeLinkTunnel,
    gatewayKey: Key,
    baselineEpochMs: Long,
    timeoutMs: Long,
  ): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline && serviceScope.isActive) {
      val stats = withContext(Dispatchers.IO) {
        runCatching { goBackend.getStatistics(tunnel) }.getOrNull()
      }
      val peerStats = stats?.peer(gatewayKey)
      val handshakeMs = peerStats?.latestHandshakeEpochMillis() ?: 0L
      if (handshakeMs > baselineEpochMs) {
        return true
      }
      delay(250L)
    }
    return false
  }

  private fun startLiveStatsLoop(
    tunnel: HomeLinkTunnel,
    gatewayKey: Key,
    paired: PairedGatewayConfig,
  ) {
    statsJob?.cancel()
    statsJob = serviceScope.launch {
      var prevRx = 0L
      var prevTx = 0L
      var lastObservedHandshakeEpoch = 0L
      var lastKeepaliveBucket = 0L
      var idleTrafficMs = 0L
      var lastSampleTimeMs = System.currentTimeMillis()
      var pingAccumulatorMs = 0L
      var cachedLatencyMs: Long? = TunnelRepository.telemetry.value.latencyMs

      while (isActive) {
        val lowDataConfig = LowDataSettingsStore.load(applicationContext)
        val plan = lowDataConfig.toWireGuardRuntimePlan()
        val uiVisible = TunnelRepository.isTelemetryScreenVisible

        val nowMs = System.currentTimeMillis()
        val elapsedMs = (nowMs - lastSampleTimeMs).coerceAtLeast(1000L)
        lastSampleTimeMs = nowMs

        val stats = withContext(Dispatchers.IO) {
          runCatching { goBackend.getStatistics(tunnel) }.getOrNull()
        }
        val rx = stats?.totalRx() ?: prevRx
        val tx = stats?.totalTx() ?: prevTx
        val deltaRx = (rx - prevRx).coerceAtLeast(0L)
        val deltaTx = (tx - prevTx).coerceAtLeast(0L)
        prevRx = rx
        prevTx = tx

        val elapsedSecFloat = elapsedMs / 1000.0
        val rxMbps = (deltaRx * 8.0) / (1_000_000.0 * elapsedSecFloat)
        val txMbps = (deltaTx * 8.0) / (1_000_000.0 * elapsedSecFloat)

        var deltaControlBytes = 0L
        val handshakeEpoch = stats?.peer(gatewayKey)?.latestHandshakeEpochMillis() ?: 0L
        if (handshakeEpoch > 0L && lastObservedHandshakeEpoch > 0L && handshakeEpoch != lastObservedHandshakeEpoch) {
          deltaControlBytes += TrafficAccountingCalculator.WIREGUARD_HANDSHAKE_BYTES
        }
        if (handshakeEpoch > 0L) {
          lastObservedHandshakeEpoch = handshakeEpoch
        }

        val durationSec = ((nowMs - connectedSinceEpochMs) / 1000L).coerceAtLeast(0L)
        val dataDelta = deltaRx + deltaTx
        if (dataDelta > 0L) {
          idleTrafficMs = 0L
        } else {
          idleTrafficMs += elapsedMs
          val ka = plan.effectiveKeepaliveSeconds
          if (ka > 0) {
            val bucket = durationSec / ka
            if (bucket > lastKeepaliveBucket) {
              lastKeepaliveBucket = bucket
              deltaControlBytes += TrafficAccountingCalculator.WIREGUARD_KEEPALIVE_PACKET_BYTES
            }
          }
        }

        val netKind = NetworkProbeHelper.accountingNetworkKind(applicationContext)
        val accountingSnap = if (dataDelta > 0L || deltaControlBytes > 0L) {
          DataAccountingStore.recordTrafficDelta(
            context = applicationContext,
            networkKind = netKind,
            deltaRoutedBytes = dataDelta,
            deltaTunnelControlBytes = deltaControlBytes,
          )
        } else {
          DataAccountingStore.load(applicationContext)
        }

        if (DataAccountingStore.shouldTriggerMonthlyWarning(applicationContext, lowDataConfig.monthlyMobileWarningMb)) {
          postMonthlyThresholdWarning(
            thresholdMb = lowDataConfig.monthlyMobileWarningMb,
            estimatedBytes = accountingSnap.month.mobile.estimatedTotalBytes,
          )
        }

        val idleLimitMs = plan.idleDisconnectMillis
        if (idleLimitMs != null && idleTrafficMs >= idleLimitMs) {
          disconnectAndStop(
            userRequested = true,
            statusNote = "Disconnected automatically after ${lowDataConfig.idleDisconnectMinutes}m idle",
          )
          return@launch
        }

        val handshakeAgeSec = if (handshakeEpoch > 0L) {
          ((nowMs - handshakeEpoch) / 1000L).coerceAtLeast(0L)
        } else {
          null
        }

        // Skip latency pings completely unless Diagnostics or Home screen is visible
        if (uiVisible) {
          pingAccumulatorMs += elapsedMs
          if (pingAccumulatorMs >= 5000L || cachedLatencyMs == null) {
            pingAccumulatorMs = 0L
            val measured = NetworkProbeHelper.measureGatewayLatencyMs(paired.tunnelIp)
            if (measured != null) {
              cachedLatencyMs = measured
              TunnelRepository.recordLatencySample(measured)
            }
          }
        } else {
          pingAccumulatorMs = 0L
        }

        val (alwaysOn, lockdown) = readAlwaysOnFlags()
        val netType = NetworkProbeHelper.currentNetworkType(applicationContext)

        TunnelRepository.update { current ->
          if (current.state != TunnelConnectionState.CONNECTED) return@update current
          current.copy(
            durationSeconds = durationSec,
            rxBytes = rx,
            txBytes = tx,
            overheadBytes = accountingSnap.session.totalTunnelDataBytes,
            rxSpeedMbps = rxMbps,
            txSpeedMbps = txMbps,
            lastHandshakeAgeSeconds = handshakeAgeSec,
            latencyMs = cachedLatencyMs,
            networkType = netType,
            isAlwaysOn = alwaysOn,
            isLockdownEnabled = lockdown,
            keepaliveSeconds = plan.effectiveKeepaliveSeconds,
            reconnectOnNetworkChangeOnly = plan.autoReconnectOnNetworkChange,
          )
        }

        val loopDelayMs = if (uiVisible || !lowDataConfig.lowDataEnabled) 1000L else 5000L
        delay(loopDelayMs)
      }
    }
  }

  private fun registerUnderlyingNetworkCallback() {
    if (networkCallback != null) return
    val request = NetworkRequest.Builder()
      .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
      .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
      .build()

    val callback = object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: Network) {
        val handle = network.networkHandle
        val previous = lastKnownNetworkHandle
        lastKnownNetworkHandle = handle

        val plan = LowDataSettingsStore.load(applicationContext).toWireGuardRuntimePlan()
        if (waitingForWifiResume && plan.autoReconnectOnNetworkChange) {
          if (NetworkProbeHelper.isOnWifi(applicationContext) || plan.allowMobileTransport) {
            scheduleRoamingReconnect()
          }
          return
        }

        if (previous != null && previous != handle) {
          if (!plan.autoReconnectOnNetworkChange) {
            serviceScope.launch {
              disconnectAndStop(
                userRequested = true,
                statusNote = "Disconnected on network change (auto-reconnect off)",
              )
            }
          } else if (!plan.allowMobileTransport && NetworkProbeHelper.isOnCellular(applicationContext)) {
            serviceScope.launch {
              pauseWaitingForAllowedNetwork("Paused on mobile data (Wi-Fi only mode)")
            }
          } else {
            scheduleRoamingReconnect()
          }
        }
      }

      override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
        val netLabel = NetworkProbeHelper.currentNetworkType(applicationContext)
        TunnelRepository.update { it.copy(networkType = netLabel) }
      }

      override fun onLost(network: Network) {
        if (lastKnownNetworkHandle == network.networkHandle &&
          !NetworkProbeHelper.hasPhysicalConnectivity(applicationContext)
        ) {
          val plan = LowDataSettingsStore.load(applicationContext).toWireGuardRuntimePlan()
          serviceScope.launch {
            if (TunnelRepository.telemetry.value.state == TunnelConnectionState.CONNECTED) {
              if (plan.autoReconnectOnNetworkChange) {
                scheduleRoamingReconnect()
              } else {
                failAndTearDown(
                  error = TunnelError.NO_NETWORK,
                  detail = "Underlying network lost and auto-reconnect is disabled.",
                )
              }
            }
          }
        }
      }
    }

    runCatching {
      connectivityManager.registerNetworkCallback(request, callback)
      networkCallback = callback
    }
  }

  private fun unregisterUnderlyingNetworkCallback() {
    networkCallback?.let { cb ->
      runCatching { connectivityManager.unregisterNetworkCallback(cb) }
    }
    networkCallback = null
    lastKnownNetworkHandle = null
  }

  private fun scheduleRoamingReconnect() {
    if (!isDesiredActive() || userInitiatedDisconnect) return
    val plan = LowDataSettingsStore.load(applicationContext).toWireGuardRuntimePlan()
    if (!plan.autoReconnectOnNetworkChange) return

    reconnectJob?.cancel()
    reconnectJob = serviceScope.launch {
      delay(500L) // debounce rapid Wi-Fi/cellular handoff
      var attempt = 1
      while (isActive && isDesiredActive() && !userInitiatedDisconnect) {
        if (attempt > plan.maxReconnectRetries) {
          failAndTearDown(
            error = TunnelError.GATEWAY_UNREACHABLE,
            detail = "Stopped reconnecting after ${plan.maxReconnectRetries} attempts on network change.",
          )
          return@launch
        }

        val networkReady = NetworkProbeHelper.hasPhysicalConnectivity(applicationContext) &&
          (plan.allowMobileTransport || NetworkProbeHelper.isOnWifi(applicationContext))

        if (networkReady) {
          startConnectFlow(reconnectAttempt = attempt)
          return@launch
        }

        val backoffMs = (1000L shl (attempt - 1).coerceAtMost(5)).coerceAtMost(plan.backoffCapMs)
        TunnelRepository.update {
          it.copy(
            state = TunnelConnectionState.CHECKING_GATEWAY,
            networkType = if (!plan.allowMobileTransport) "Waiting for Wi-Fi…" else "Waiting for network…",
            reconnectAttempt = attempt,
          )
        }
        updateNotification("Reconnecting ($attempt/${plan.maxReconnectRetries})…")
        delay(backoffMs)
        attempt++
      }
    }
  }

  private fun handleScreenOff() {
    if (userInitiatedDisconnect || !isDesiredActive()) return
    if (TunnelRepository.telemetry.value.state != TunnelConnectionState.CONNECTED) return
    val plan = LowDataSettingsStore.load(applicationContext).toWireGuardRuntimePlan()
    val pauseDelayMs = plan.pauseOnScreenOffMillis ?: return

    screenOffPauseJob?.cancel()
    screenOffPauseJob = serviceScope.launch {
      delay(pauseDelayMs)
      if (!isDesiredActive() || userInitiatedDisconnect) return@launch
      if (TunnelRepository.telemetry.value.state != TunnelConnectionState.CONNECTED) return@launch

      pausedByScreenOff = true
      statsJob?.cancel()
      tearDownBackend()
      val (alwaysOn, lockdown) = readAlwaysOnFlags()
      TunnelRepository.resetToIdle(
        networkType = NetworkProbeHelper.currentNetworkType(applicationContext),
        alwaysOn = alwaysOn,
        lockdown = lockdown,
        pausedForScreenOff = true,
        statusNote = "Paused while screen off to save data; resumes when screen turns on.",
      )
      updateNotification("Paused (screen off)")
    }
  }

  private fun handleScreenOn() {
    screenOffPauseJob?.cancel()
    if (pausedByScreenOff && isDesiredActive() && !userInitiatedDisconnect) {
      pausedByScreenOff = false
      startConnectFlow(reconnectAttempt = 0)
    }
  }

  private suspend fun pauseWaitingForAllowedNetwork(reason: String) {
    waitingForWifiResume = true
    statsJob?.cancel()
    tearDownBackend()
    val (alwaysOn, lockdown) = readAlwaysOnFlags()
    TunnelRepository.resetToIdle(
      networkType = NetworkProbeHelper.currentNetworkType(applicationContext),
      alwaysOn = alwaysOn,
      lockdown = lockdown,
      statusNote = reason,
    )
    updateNotification(reason)
  }

  private suspend fun failAndTearDown(error: TunnelError, detail: String?) {
    statsJob?.cancel()
    screenOffPauseJob?.cancel()
    pausedByScreenOff = false
    waitingForWifiResume = false
    tearDownBackend()
    setDesiredActive(false)
    unregisterUnderlyingNetworkCallback()
    val (alwaysOn, lockdown) = readAlwaysOnFlags()
    TunnelRepository.update {
      it.copy(
        state = TunnelConnectionState.ERROR,
        error = error,
        errorDetail = detail,
        isPausedForScreenOff = false,
        durationSeconds = 0L,
        rxSpeedMbps = 0.0,
        txSpeedMbps = 0.0,
        latencyMs = null,
        networkType = NetworkProbeHelper.currentNetworkType(applicationContext),
        isAlwaysOn = alwaysOn,
        isLockdownEnabled = lockdown,
      )
    }
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  private fun disconnectAndStop(userRequested: Boolean, statusNote: String? = null) {
    userInitiatedDisconnect = userRequested
    pausedByScreenOff = false
    waitingForWifiResume = false
    setDesiredActive(false)
    connectJob?.cancel()
    statsJob?.cancel()
    reconnectJob?.cancel()
    screenOffPauseJob?.cancel()
    unregisterUnderlyingNetworkCallback()

    serviceScope.launch {
      tearDownBackend()
      val (alwaysOn, lockdown) = readAlwaysOnFlags()
      val netLabel = NetworkProbeHelper.currentNetworkType(applicationContext)
      if (userRequested) {
        TunnelRepository.resetToIdle(
          networkType = netLabel,
          alwaysOn = alwaysOn,
          lockdown = lockdown,
          pausedForScreenOff = false,
          statusNote = statusNote,
        )
      } else {
        TunnelRepository.update {
          it.copy(
            state = TunnelConnectionState.ERROR,
            error = TunnelError.VPN_REVOKED,
            errorDetail = "VPN session revoked by system.",
            isPausedForScreenOff = false,
            durationSeconds = 0L,
            rxSpeedMbps = 0.0,
            txSpeedMbps = 0.0,
            latencyMs = null,
            networkType = netLabel,
            isAlwaysOn = alwaysOn,
            isLockdownEnabled = lockdown,
          )
        }
      }
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
    }
  }

  private suspend fun tearDownBackend() {
    val tunnel = activeTunnel ?: return
    withContext(Dispatchers.IO) {
      runCatching {
        if (goBackend.getState(tunnel) != Tunnel.State.DOWN) {
          goBackend.setState(tunnel, Tunnel.State.DOWN, null)
        }
      }
    }
  }

  private fun ensureTunnelHandle(): HomeLinkTunnel {
    return activeTunnel ?: HomeLinkTunnel {
      if (!userInitiatedDisconnect && !pausedByScreenOff && !waitingForWifiResume && isDesiredActive()) {
        serviceScope.launch {
          disconnectAndStop(userRequested = false)
        }
      }
    }.also {
      activeTunnel = it
      GoBackendHolder.activeTunnel = it
    }
  }

  private suspend fun readAlwaysOnFlags(): Pair<Boolean, Boolean> = withContext(Dispatchers.IO) {
    val alwaysOn = runCatching { goBackend.isAlwaysOn }.getOrDefault(false)
    val lockdown = runCatching { goBackend.isLockdownEnabled }.getOrDefault(false)
    alwaysOn to lockdown
  }

  private fun promoteToForeground(statusText: String) {
    val notification = buildNotification(statusText)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startForeground(
        NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
      )
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  private fun updateNotification(statusText: String) {
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    nm.notify(NOTIFICATION_ID, buildNotification(statusText))
  }

  private fun buildNotification(statusText: String): Notification {
    val openIntent = Intent(this, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val openPendingIntent = PendingIntent.getActivity(
      this,
      100,
      openIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val disconnectIntent = Intent(this, HomeLinkVpnService::class.java).apply {
      action = ACTION_DISCONNECT
    }
    val disconnectPendingIntent = PendingIntent.getService(
      this,
      101,
      disconnectIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle(getString(R.string.app_name))
      .setContentText(statusText)
      .setContentIntent(openPendingIntent)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .addAction(
        0,
        getString(R.string.home_disconnect_action),
        disconnectPendingIntent,
      )
      .build()
  }

  private fun postMonthlyThresholdWarning(thresholdMb: Long, estimatedBytes: Long) {
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val openIntent = Intent(this, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val pendingIntent = PendingIntent.getActivity(
      this,
      102,
      openIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle("HomeLink Mobile Data Warning")
      .setContentText(
        "Estimated monthly mobile usage (${formatBytes(estimatedBytes)}) exceeded your $thresholdMb MB limit.",
      )
      .setContentIntent(pendingIntent)
      .setAutoCancel(true)
      .build()

    runCatching { nm.notify(ALERT_NOTIFICATION_ID, notification) }
  }

  private fun setDesiredActive(active: Boolean) {
    getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putBoolean(KEY_DESIRED_ACTIVE, active)
      .apply()
  }

  private fun isDesiredActive(): Boolean {
    return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .getBoolean(KEY_DESIRED_ACTIVE, false)
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    runCatching { unregisterReceiver(screenStateReceiver) }
    connectJob?.cancel()
    statsJob?.cancel()
    reconnectJob?.cancel()
    screenOffPauseJob?.cancel()
    unregisterUnderlyingNetworkCallback()
    serviceScope.cancel()
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL_ID = "homelink_vpn_channel"
    private const val ALERT_CHANNEL_ID = "homelink_alerts_channel"
    private const val NOTIFICATION_ID = 4201
    private const val ALERT_NOTIFICATION_ID = 4202
    private const val HANDSHAKE_TIMEOUT_MS = 10_000L
    private const val PREFS_NAME = "homelink_vpn_prefs"
    private const val KEY_DESIRED_ACTIVE = "desired_active"

    const val ACTION_CONNECT = "com.example.vpn.ACTION_CONNECT"
    const val ACTION_DISCONNECT = "com.example.vpn.ACTION_DISCONNECT"
    const val ACTION_ALWAYS_ON = "com.example.vpn.ACTION_ALWAYS_ON"

    fun ensureNotificationChannel(context: Context) {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      if (nm.getNotificationChannel(CHANNEL_ID) == null) {
        val channel = NotificationChannel(
          CHANNEL_ID,
          "HomeLink VPN Tunnel",
          NotificationManager.IMPORTANCE_LOW,
        ).apply {
          description = "Persistent status notification while WireGuard tunnel is active"
        }
        nm.createNotificationChannel(channel)
      }
      if (nm.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
        val alertChannel = NotificationChannel(
          ALERT_CHANNEL_ID,
          "HomeLink Data Warnings",
          NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
          description = "Alerts when estimated monthly mobile data usage reaches your threshold"
        }
        nm.createNotificationChannel(alertChannel)
      }
    }

    fun startConnect(context: Context) {
      val intent = Intent(context, HomeLinkVpnService::class.java).apply {
        action = ACTION_CONNECT
      }
      ContextCompat.startForegroundService(context, intent)
    }

    fun startFromAlwaysOn(context: Context) {
      val intent = Intent(context, HomeLinkVpnService::class.java).apply {
        action = ACTION_ALWAYS_ON
      }
      ContextCompat.startForegroundService(context, intent)
    }

    fun stopDisconnect(context: Context) {
      val intent = Intent(context, HomeLinkVpnService::class.java).apply {
        action = ACTION_DISCONNECT
      }
      context.startService(intent)
    }
  }
}
