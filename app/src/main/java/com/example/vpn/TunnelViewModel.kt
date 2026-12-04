package com.example.vpn

import android.app.Application
import android.content.Intent
import android.net.VpnService
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.lowdata.DataAccountingSnapshot
import com.example.lowdata.DataAccountingStore
import com.example.lowdata.KeepalivePreset
import com.example.lowdata.LowDataConnectConfig
import com.example.lowdata.LowDataSettingsStore
import com.example.lowdata.NetworkProfile
import com.example.pairing.PairedGatewayConfig
import com.example.security.KeystoreSecureVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TunnelViewModel(application: Application) : AndroidViewModel(application) {

  private val vault = KeystoreSecureVault(application.applicationContext)
  private val goBackend = GoBackendHolder.get(application.applicationContext)

  val telemetry: StateFlow<TunnelTelemetrySnapshot> = TunnelRepository.telemetry
  val lowDataConfig: StateFlow<LowDataConnectConfig> = LowDataSettingsStore.config
  val accountingSnapshot: StateFlow<DataAccountingSnapshot> = DataAccountingStore.snapshot

  private val _pairedGateway = MutableStateFlow<PairedGatewayConfig?>(null)
  val pairedGateway: StateFlow<PairedGatewayConfig?> = _pairedGateway.asStateFlow()

  private val _pendingVpnPermissionIntent = MutableStateFlow<Intent?>(null)
  val pendingVpnPermissionIntent: StateFlow<Intent?> = _pendingVpnPermissionIntent.asStateFlow()

  init {
    LowDataSettingsStore.load(application.applicationContext)
    DataAccountingStore.load(application.applicationContext)
    refreshStatus()
  }

  fun refreshStatus() {
    viewModelScope.launch {
      TunnelRepository.syncPreferences(getApplication())
      DataAccountingStore.load(getApplication())
      val paired = vault.getPairedGateway()
      _pairedGateway.value = paired

      val netLabel = NetworkProbeHelper.currentNetworkType(getApplication())
      val (alwaysOn, lockdown) = withContext(Dispatchers.IO) {
        val ao = runCatching { goBackend.isAlwaysOn }.getOrDefault(false)
        val ld = runCatching { goBackend.isLockdownEnabled }.getOrDefault(false)
        ao to ld
      }

      TunnelRepository.update { current ->
        current.copy(
          networkType = netLabel,
          isAlwaysOn = alwaysOn,
          isLockdownEnabled = lockdown,
        )
      }
    }
  }

  fun setTelemetryScreenVisible(visible: Boolean) {
    TunnelRepository.setTelemetryScreenVisible(visible)
  }

  fun toggleTunnel() {
    val current = telemetry.value
    when (current.state) {
      TunnelConnectionState.CONNECTED,
      TunnelConnectionState.CHECKING_GATEWAY,
      TunnelConnectionState.HANDSHAKING,
      TunnelConnectionState.VERIFYING_INTERNET -> {
        if (current.isAlwaysOn || current.isLockdownEnabled) {
          return
        }
        HomeLinkVpnService.stopDisconnect(getApplication())
      }
      TunnelConnectionState.IDLE,
      TunnelConnectionState.ERROR -> {
        val prepareIntent = VpnService.prepare(getApplication())
        if (prepareIntent != null) {
          _pendingVpnPermissionIntent.value = prepareIntent
        } else {
          HomeLinkVpnService.startConnect(getApplication())
        }
      }
    }
  }

  fun forceDisconnect() {
    if (telemetry.value.state != TunnelConnectionState.IDLE) {
      HomeLinkVpnService.stopDisconnect(getApplication())
    }
  }

  fun onVpnPermissionLauncherConsumed() {
    _pendingVpnPermissionIntent.value = null
  }

  fun onVpnPermissionResult(granted: Boolean) {
    _pendingVpnPermissionIntent.value = null
    if (granted) {
      HomeLinkVpnService.startConnect(getApplication())
    } else {
      TunnelRepository.update {
        it.copy(
          state = TunnelConnectionState.ERROR,
          error = TunnelError.VPN_PERMISSION_DENIED,
          errorDetail = "User declined Android VPN permission.",
        )
      }
    }
  }

  // Low Data Connect Settings Actions
  fun setLowDataEnabled(enabled: Boolean) {
    LowDataSettingsStore.update(getApplication()) { it.copy(lowDataEnabled = enabled) }
    TunnelRepository.syncPreferences(getApplication())
  }

  fun selectKeepalivePreset(preset: KeepalivePreset) {
    LowDataSettingsStore.update(getApplication()) { it.copy(keepalivePreset = preset) }
    TunnelRepository.syncPreferences(getApplication())
  }

  fun setCustomKeepaliveSeconds(seconds: Int) {
    LowDataSettingsStore.update(getApplication()) {
      it.copy(
        keepalivePreset = KeepalivePreset.CUSTOM,
        customKeepaliveSeconds = seconds.coerceIn(10, 600),
      )
    }
    TunnelRepository.syncPreferences(getApplication())
  }

  fun setAutoReconnectOnNetworkChange(enabled: Boolean) {
    LowDataSettingsStore.update(getApplication()) { it.copy(autoReconnectOnNetworkChange = enabled) }
    TunnelRepository.syncPreferences(getApplication())
  }

  fun setWifiOnly(wifiOnly: Boolean) {
    LowDataSettingsStore.update(getApplication()) {
      it.copy(
        wifiOnly = wifiOnly,
        mobileDataAllowed = if (wifiOnly) false else it.mobileDataAllowed,
      )
    }
    TunnelRepository.syncPreferences(getApplication())
  }

  fun setMobileDataAllowed(allowed: Boolean) {
    LowDataSettingsStore.update(getApplication()) {
      it.copy(
        mobileDataAllowed = allowed,
        wifiOnly = if (allowed) false else it.wifiOnly,
      )
    }
    TunnelRepository.syncPreferences(getApplication())
  }

  fun setMaxReconnectRetries(retries: Int) {
    LowDataSettingsStore.update(getApplication()) {
      it.copy(maxReconnectRetries = retries.coerceIn(1, 20))
    }
  }

  fun setBackoffCapSeconds(seconds: Int) {
    LowDataSettingsStore.update(getApplication()) {
      it.copy(backoffCapSeconds = seconds.coerceIn(5, 300))
    }
  }

  fun setIdleDisconnectMinutes(minutes: Int) {
    LowDataSettingsStore.update(getApplication()) {
      it.copy(idleDisconnectMinutes = minutes.coerceAtLeast(0))
    }
  }

  fun setPauseOnScreenOffMinutes(minutes: Int) {
    LowDataSettingsStore.update(getApplication()) {
      it.copy(pauseOnScreenOffMinutes = minutes.coerceAtLeast(0))
    }
  }

  fun setMonthlyMobileWarningMb(mb: Long) {
    LowDataSettingsStore.update(getApplication()) {
      it.copy(monthlyMobileWarningMb = mb.coerceAtLeast(0L))
    }
  }

  fun selectNetworkProfile(profile: NetworkProfile) {
    LowDataSettingsStore.applyNetworkProfile(getApplication(), profile)
    TunnelRepository.syncPreferences(getApplication())
  }

  fun setCustomProfileLabel(label: String) {
    LowDataSettingsStore.update(getApplication()) {
      it.copy(customProfileLabel = label.take(48))
    }
  }
}
