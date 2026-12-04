package com.example.diagnostics

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.security.KeystoreSecureVault
import com.example.vpn.TunnelConnectionState
import com.example.vpn.TunnelRepository
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DiagnosticsViewModel(application: Application) : AndroidViewModel(application) {

  private val vault = KeystoreSecureVault(application.applicationContext)
  private val runner = DiagnosticsRunner(
    vaultReader = KeystoreDiagnosticsVaultReader(vault),
    probeBackend = AndroidDiagnosticsProbeBackend(application.applicationContext),
  )

  private val _uiState = MutableStateFlow(DiagnosticsUiState())
  val uiState: StateFlow<DiagnosticsUiState> = _uiState.asStateFlow()

  private var runJob: Job? = null
  private var copiedResetJob: Job? = null

  init {
    TunnelRepository.syncPreferences(application.applicationContext)
    viewModelScope.launch {
      TunnelRepository.telemetry.collect { telemetry ->
        _uiState.update { current ->
          val routingLabel = if (telemetry.state == TunnelConnectionState.CONNECTED) {
            "Full tunnel (0.0.0.0/0, ::/0)"
          } else {
            "Disconnected"
          }
          current.copy(
            activeError = telemetry.error ?: if (!current.isRunning && current.lastRunTimestampIso != null) current.activeError else null,
            activeErrorDetail = telemetry.errorDetail ?: if (!current.isRunning && current.lastRunTimestampIso != null) current.activeErrorDetail else null,
            latencyHistoryMs = telemetry.latencyHistoryMs,
            lastLatencyMs = telemetry.latencyMs ?: telemetry.latencyHistoryMs.lastOrNull(),
            routedTrafficBytes = telemetry.routedBytes,
            tunnelOverheadBytes = telemetry.overheadBytes,
            routingModeLabel = routingLabel,
            keepaliveSeconds = telemetry.keepaliveSeconds,
            reconnectOnNetworkChangeOnly = telemetry.reconnectOnNetworkChangeOnly,
          )
        }
      }
    }
  }

  fun runChecks() {
    if (_uiState.value.isRunning) return
    runJob?.cancel()
    runJob = viewModelScope.launch {
      val telemetrySnapshot = TunnelRepository.telemetry.value
      _uiState.update {
        it.copy(
          isRunning = true,
          activeError = telemetrySnapshot.error,
          activeErrorDetail = telemetrySnapshot.errorDetail,
          checks = defaultDiagnosticChecks(),
        )
      }

      val finalResult = runner.runSequentialChecks(telemetrySnapshot) { progress ->
        _uiState.update { current ->
          current.copy(
            checks = progress.checks,
            activeError = progress.detectedError,
            activeErrorDetail = progress.detectedErrorDetail,
            lastLatencyMs = progress.measuredLatencyMs ?: current.lastLatencyMs,
          )
        }
      }

      _uiState.update { current ->
        val latestTelemetry = TunnelRepository.telemetry.value
        current.copy(
          isRunning = false,
          lastRunTimestampIso = Instant.now().toString(),
          checks = finalResult.checks,
          activeError = finalResult.detectedError,
          activeErrorDetail = finalResult.detectedErrorDetail,
          latencyHistoryMs = latestTelemetry.latencyHistoryMs,
          lastLatencyMs = finalResult.measuredLatencyMs ?: latestTelemetry.latencyMs,
        )
      }
    }
  }

  fun setKeepaliveSeconds(seconds: Int) {
    TunnelRepository.updateKeepalivePreference(getApplication(), seconds)
  }

  fun setReconnectOnNetworkChangeOnly(enabled: Boolean) {
    TunnelRepository.updateReconnectOnNetworkChangeOnly(getApplication(), enabled)
  }

  fun copyDiagnosticReport() {
    viewModelScope.launch {
      val telemetry = TunnelRepository.telemetry.value
      val paired = vault.getPairedGateway()
      val report = DiagnosticReportFormatter.formatReport(
        uiState = _uiState.value,
        telemetry = telemetry,
        paired = paired,
      )
      val clipboard = getApplication<Application>()
        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
      clipboard.setPrimaryClip(ClipData.newPlainText("HomeLink Diagnostics", report))

      _uiState.update { it.copy(reportCopied = true) }
      copiedResetJob?.cancel()
      copiedResetJob = viewModelScope.launch {
        delay(2500L)
        _uiState.update { it.copy(reportCopied = false) }
      }
    }
  }
}
