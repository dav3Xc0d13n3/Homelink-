package com.example.pairing

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.network.WifiCheckState
import com.example.network.WifiHomeChecker
import com.example.security.KeystoreSecureVault
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PairingWizardStep(val stepNumber: Int, val label: String) {
  Step1WifiCheck(1, "1. Home Wi-Fi"),
  Step2Capture(2, "2. Scan / Code"),
  Step3Posting(3, "3. Pin & Pair"),
  Step4Saving(4, "4. Keystore"),
  Step5Success(5, "5. Paired"),
}

enum class PairingCaptureMode {
  QrScan,
  ManualCode,
}

data class Stage2PairingUiState(
  val isLoading: Boolean = true,
  val deviceIdentity: DeviceIdentity? = null,
  val pairedGateway: PairedGatewayConfig? = null,
  val wifiState: WifiCheckState = WifiCheckState(
    isOnWifi = false,
    ssid = null,
    hasSsidPermission = false,
    transportLabel = "Checking…",
  ),
  val wizardStep: PairingWizardStep = PairingWizardStep.Step1WifiCheck,
  val captureMode: PairingCaptureMode = PairingCaptureMode.QrScan,
  val manualGatewayUrl: String = "https://192.168.1.50:8443",
  val manualCode: String = "",
  val manualFingerprint: String = "",
  val activeError: PairingError? = null,
  val isDebugBuild: Boolean = BuildConfig.DEBUG,
  val useDebugFakeGateway: Boolean = false,
  val statusBannerMessage: String? = null,
)

class PairingViewModel(application: Application) : AndroidViewModel(application) {

  private val vault = KeystoreSecureVault(application.applicationContext)
  private val wifiChecker = WifiHomeChecker(application.applicationContext)

  private val _uiState = MutableStateFlow(Stage2PairingUiState())
  val uiState: StateFlow<Stage2PairingUiState> = _uiState.asStateFlow()

  init {
    bootstrap()
  }

  private fun bootstrap() {
    viewModelScope.launch {
      val identity = vault.ensureDeviceIdentityInitialized()
      val paired = vault.getPairedGateway()
      val wifi = wifiChecker.inspectNetwork()
      _uiState.update { state ->
        state.copy(
          isLoading = false,
          deviceIdentity = identity,
          pairedGateway = paired,
          wifiState = wifi,
          wizardStep = if (paired != null) PairingWizardStep.Step5Success else PairingWizardStep.Step1WifiCheck,
        )
      }
    }
  }

  fun refreshWifiCheck() {
    viewModelScope.launch {
      val wifi = wifiChecker.inspectNetwork()
      _uiState.update { state ->
        val clearedError = if (wifi.isOnWifi && state.activeError is PairingError.NotOnHomeWifi) {
          null
        } else {
          state.activeError
        }
        state.copy(wifiState = wifi, activeError = clearedError)
      }
    }
  }

  fun proceedFromWifiStep() {
    viewModelScope.launch {
      val wifi = wifiChecker.inspectNetwork()
      val state = _uiState.value
      val debugBypass = BuildConfig.DEBUG && state.useDebugFakeGateway
      if (!wifi.isOnWifi && !debugBypass) {
        _uiState.update {
          it.copy(
            wifiState = wifi,
            activeError = PairingError.NotOnHomeWifi(wifi.transportLabel),
          )
        }
        return@launch
      }

      _uiState.update {
        it.copy(
          wifiState = wifi,
          activeError = null,
          wizardStep = PairingWizardStep.Step2Capture,
        )
      }
    }
  }

  fun setCaptureMode(mode: PairingCaptureMode) {
    _uiState.update { it.copy(captureMode = mode, activeError = null) }
  }

  fun updateManualGatewayUrl(url: String) {
    _uiState.update { it.copy(manualGatewayUrl = url, activeError = null) }
  }

  fun updateManualCode(code: String) {
    val digits = code.filter { it.isDigit() }.take(6)
    _uiState.update { it.copy(manualCode = digits, activeError = null) }
  }

  fun updateManualFingerprint(fingerprint: String) {
    _uiState.update { it.copy(manualFingerprint = fingerprint, activeError = null) }
  }

  fun setDebugFakeGatewayEnabled(enabled: Boolean) {
    if (!BuildConfig.DEBUG) return
    _uiState.update { it.copy(useDebugFakeGateway = enabled, activeError = null) }
  }

  fun backToStep1() {
    _uiState.update { it.copy(wizardStep = PairingWizardStep.Step1WifiCheck, activeError = null) }
    refreshWifiCheck()
  }

  fun backToStep2() {
    _uiState.update { it.copy(wizardStep = PairingWizardStep.Step2Capture, activeError = null) }
  }

  fun startFreshPairing() {
    _uiState.update { it.copy(wizardStep = PairingWizardStep.Step1WifiCheck, activeError = null) }
    refreshWifiCheck()
  }

  fun onQrCodeScanned(rawPayload: String) {
    if (_uiState.value.wizardStep != PairingWizardStep.Step2Capture) return

    val parsed = QrPayloadParser.parse(rawPayload)
    parsed.onFailure { throwable ->
      val err = (throwable as? PairingValidationException)?.pairingError
        ?: PairingError.InvalidPairing("Invalid QR pairing format.")
      _uiState.update { it.copy(activeError = err) }
    }.onSuccess { qr ->
      executePairing(
        gatewayUrl = qr.gatewayUrl,
        token = qr.token,
        fingerprint = qr.gatewayFingerprint,
      )
    }
  }

  fun submitManualPairing() {
    val state = _uiState.value
    val url = state.manualGatewayUrl.trim().trimEnd('/')
    val code = state.manualCode.trim()
    val fingerprint = state.manualFingerprint.trim().takeIf { it.isNotEmpty() }

    if (!url.startsWith("https://", ignoreCase = true)) {
      _uiState.update {
        it.copy(activeError = PairingError.InvalidPairing("Gateway URL must start with https://."))
      }
      return
    }

    if (code.length != 6) {
      _uiState.update {
        it.copy(activeError = PairingError.InvalidPairing("Enter the 6-digit single-use code shown on your home gateway."))
      }
      return
    }

    if (fingerprint != null && FingerprintPinVerifier.parseSha256Bytes(fingerprint) == null) {
      _uiState.update {
        it.copy(activeError = PairingError.InvalidPairing("Fingerprint must be sha256/<base64> or 64-character SHA-256 hex."))
      }
      return
    }

    executePairing(
      gatewayUrl = url,
      token = code,
      fingerprint = fingerprint,
    )
  }

  private fun executePairing(
    gatewayUrl: String,
    token: String,
    fingerprint: String?,
  ) {
    viewModelScope.launch {
      val wifi = wifiChecker.inspectNetwork()
      val stateSnapshot = _uiState.value
      val debugBypass = BuildConfig.DEBUG && stateSnapshot.useDebugFakeGateway
      if (!wifi.isOnWifi && !debugBypass) {
        _uiState.update {
          it.copy(
            wifiState = wifi,
            wizardStep = PairingWizardStep.Step1WifiCheck,
            activeError = PairingError.NotOnHomeWifi(wifi.transportLabel),
          )
        }
        return@launch
      }

      // Ensure an on-device WireGuard keypair exists before posting public key
      val identity = vault.ensureDeviceIdentityInitialized()
      _uiState.update {
        it.copy(
          deviceIdentity = identity,
          wizardStep = PairingWizardStep.Step3Posting,
          activeError = null,
        )
      }

      val repository = PairingRepositoryProvider.get(useDebugFakeGateway = stateSnapshot.useDebugFakeGateway)
      val attempt = PairingAttempt(
        gatewayUrl = gatewayUrl,
        token = token,
        gatewayFingerprint = fingerprint,
        deviceId = identity.deviceId,
        deviceName = identity.deviceName,
        devicePublicKey = identity.publicKeyBase64,
      )

      when (val result = repository.pairWithGateway(attempt)) {
        is PairingResult.Failure -> {
          _uiState.update {
            it.copy(
              wizardStep = PairingWizardStep.Step2Capture,
              activeError = result.error,
            )
          }
        }
        is PairingResult.Success -> {
          _uiState.update { it.copy(wizardStep = PairingWizardStep.Step4Saving) }
          vault.savePairedGateway(result.config)
          _uiState.update {
            it.copy(
              pairedGateway = result.config,
              wizardStep = PairingWizardStep.Step5Success,
              manualCode = "",
              activeError = null,
            )
          }
        }
      }
    }
  }

  fun updateDeviceName(newName: String) {
    viewModelScope.launch {
      val updated = vault.updateDeviceName(newName)
      _uiState.update {
        it.copy(
          deviceIdentity = updated,
          statusBannerMessage = "Device name saved.",
        )
      }
    }
  }

  fun regenerateKeypair() {
    viewModelScope.launch {
      val identity = vault.ensureDeviceIdentityInitialized()
      _uiState.update {
        it.copy(
          deviceIdentity = identity,
          statusBannerMessage = "Generated new WireGuard keypair in Android Keystore.",
        )
      }
    }
  }

  fun unpairDevice() {
    viewModelScope.launch {
      val clearedIdentity = vault.unpairAndDeleteKeysAndConfig()
      val wifi = wifiChecker.inspectNetwork()
      _uiState.update {
        it.copy(
          deviceIdentity = clearedIdentity,
          pairedGateway = null,
          wifiState = wifi,
          wizardStep = PairingWizardStep.Step1WifiCheck,
          manualCode = "",
          activeError = null,
          statusBannerMessage = "Unpaired device. WireGuard keys and gateway config deleted.",
        )
      }
    }
  }

  fun clearStatusBanner() {
    _uiState.update { it.copy(statusBannerMessage = null) }
  }
}
