package com.example.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.pairing.PairedGatewayConfig
import com.example.pairing.PairingCaptureMode
import com.example.pairing.PairingError
import com.example.pairing.PairingWizardStep
import com.example.pairing.Stage2PairingUiState
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryCard
import com.example.ui.theme.AmberPulse
import com.example.ui.theme.AmberPulseDim
import com.example.ui.theme.CrimsonCoral
import com.example.ui.theme.CrimsonCoralDim
import com.example.ui.theme.ElectricMint
import com.example.ui.theme.ElectricMintDim
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.ObsidianSurfaceVariant
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalCyanDim
import com.example.ui.theme.TelemetryMonoLarge
import com.example.ui.theme.TelemetryMonoMedium

@Composable
fun SecurePairingScreen(
  uiState: Stage2PairingUiState,
  onRefreshWifi: () -> Unit,
  onProceedFromWifi: () -> Unit,
  onSelectCaptureMode: (PairingCaptureMode) -> Unit,
  onQrScanned: (String) -> Unit,
  onGatewayUrlChange: (String) -> Unit,
  onCodeChange: (String) -> Unit,
  onFingerprintChange: (String) -> Unit,
  onSubmitManualPair: () -> Unit,
  onBackToStep1: () -> Unit,
  onStartFreshPairing: () -> Unit,
  onOpenSettings: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val scrollState = rememberScrollState()

  val locationPermLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions(),
  ) {
    onRefreshWifi()
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .verticalScroll(scrollState)
      .padding(horizontal = 20.dp, vertical = 16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .widthIn(max = 620.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = stringResource(R.string.pair_title),
          style = MaterialTheme.typography.headlineMedium,
          color = InkPrimary,
        )
        Row(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          StatusPill(
            text = stringResource(R.string.stage2_badge),
            dotColor = SignalCyan,
            backgroundColor = SignalCyanDim.copy(alpha = 0.55f),
          )
          if (uiState.isDebugBuild && uiState.useDebugFakeGateway) {
            StatusPill(
              text = stringResource(R.string.stage2_debug_fake_badge),
              dotColor = AmberPulse,
              backgroundColor = AmberPulseDim.copy(alpha = 0.7f),
            )
          }
        }
      }

      Text(
        text = stringResource(R.string.pair_subtitle),
        style = MaterialTheme.typography.bodyMedium,
        color = InkSecondary,
      )

      // 5-Step Progress Strip
      StepProgressStrip(currentStep = uiState.wizardStep)

      // Error Card if any
      uiState.activeError?.let { error ->
        PairingErrorCard(error = error)
      }

      when (uiState.wizardStep) {
        PairingWizardStep.Step1WifiCheck -> {
          Step1WifiCheckCard(
            uiState = uiState,
            onRefreshWifi = onRefreshWifi,
            onRequestSsidPermission = {
              locationPermLauncher.launch(
                arrayOf(
                  Manifest.permission.ACCESS_FINE_LOCATION,
                  Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
              )
            },
            onContinue = onProceedFromWifi,
          )
        }
        PairingWizardStep.Step2Capture -> {
          Step2CaptureCard(
            uiState = uiState,
            onSelectCaptureMode = onSelectCaptureMode,
            onQrScanned = onQrScanned,
            onGatewayUrlChange = onGatewayUrlChange,
            onCodeChange = onCodeChange,
            onFingerprintChange = onFingerprintChange,
            onSubmitManualPair = onSubmitManualPair,
            onBack = onBackToStep1,
          )
        }
        PairingWizardStep.Step3Posting -> {
          PairingProgressCard(
            title = stringResource(R.string.stage2_posting_title),
            body = stringResource(R.string.stage2_posting_body),
          )
        }
        PairingWizardStep.Step4Saving -> {
          PairingProgressCard(
            title = stringResource(R.string.stage2_saving_title),
            body = stringResource(R.string.stage2_saving_body),
          )
        }
        PairingWizardStep.Step5Success -> {
          val paired = uiState.pairedGateway
          if (paired != null) {
            Step5SuccessCard(
              config = paired,
              devicePublicKey = uiState.deviceIdentity?.publicKeyBase64.orEmpty(),
              onOpenSettings = onOpenSettings,
              onRePair = onStartFreshPairing,
            )
          } else {
            Step1WifiCheckCard(
              uiState = uiState,
              onRefreshWifi = onRefreshWifi,
              onRequestSsidPermission = {
                locationPermLauncher.launch(
                  arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                  ),
                )
              },
              onContinue = onProceedFromWifi,
            )
          }
        }
      }

      Spacer(modifier = Modifier.height(8.dp))
    }
  }
}

@Composable
private fun StepProgressStrip(currentStep: PairingWizardStep) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    PairingWizardStep.entries.forEach { step ->
      val isActive = step == currentStep
      val isDone = step.stepNumber < currentStep.stepNumber
      val border = when {
        isActive -> SignalCyan
        isDone -> ElectricMint.copy(alpha = 0.6f)
        else -> ObsidianOutline
      }
      val bg = when {
        isActive -> SignalCyanDim.copy(alpha = 0.55f)
        isDone -> ElectricMintDim.copy(alpha = 0.35f)
        else -> ObsidianSurfaceVariant
      }
      val textColor = when {
        isActive -> SignalCyan
        isDone -> ElectricMint
        else -> InkMuted
      }

      Surface(
        modifier = Modifier.weight(1f),
        shape = MaterialTheme.shapes.extraSmall,
        color = bg,
        border = BorderStroke(1.dp, border),
      ) {
        Text(
          text = step.stepNumber.toString(),
          style = MaterialTheme.typography.labelMedium,
          color = textColor,
          modifier = Modifier.padding(vertical = 8.dp, horizontal = 10.dp),
        )
      }
    }
  }
}

@Composable
private fun PairingErrorCard(error: PairingError) {
  TelemetryCard(
    borderColor = CrimsonCoral.copy(alpha = 0.65f),
    containerColor = CrimsonCoralDim.copy(alpha = 0.35f),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.ErrorOutline,
        contentDescription = error.title,
        tint = CrimsonCoral,
      )
      Text(
        text = error.title,
        style = MaterialTheme.typography.titleMedium,
        color = CrimsonCoral,
        modifier = Modifier.testTag("stage2_pairing_error_title"),
      )
    }
    Text(
      text = error.message,
      style = MaterialTheme.typography.bodyLarge,
      color = InkPrimary,
    )
    Text(
      text = error.guidance,
      style = MaterialTheme.typography.bodyMedium,
      color = InkSecondary,
    )
  }
}

@Composable
private fun Step1WifiCheckCard(
  uiState: Stage2PairingUiState,
  onRefreshWifi: () -> Unit,
  onRequestSsidPermission: () -> Unit,
  onContinue: () -> Unit,
) {
  val wifi = uiState.wifiState
  val debugOverride = uiState.isDebugBuild && uiState.useDebugFakeGateway
  val canProceed = wifi.isOnWifi || debugOverride

  TelemetryCard(
    borderColor = if (wifi.isOnWifi) ElectricMint.copy(alpha = 0.45f) else AmberPulse.copy(alpha = 0.45f),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Icon(
          imageVector = if (wifi.isOnWifi) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
          contentDescription = wifi.transportLabel,
          tint = if (wifi.isOnWifi) ElectricMint else AmberPulse,
        )
        Text(
          text = stringResource(R.string.stage2_wifi_title),
          style = MaterialTheme.typography.titleMedium,
          color = InkPrimary,
        )
      }
      StatusPill(
        text = if (wifi.isOnWifi) "On Wi-Fi" else wifi.transportLabel,
        dotColor = if (wifi.isOnWifi) ElectricMint else AmberPulse,
        backgroundColor = ObsidianSurfaceVariant,
      )
    }

    if (wifi.isOnWifi) {
      val ssidDisplay = wifi.ssid ?: if (wifi.hasSsidPermission) {
        "Connected (SSID unavailable — enable device Location)"
      } else {
        "Connected (Grant location permission to show SSID)"
      }
      DetailLine(
        label = "Active Wi-Fi SSID",
        value = ssidDisplay,
        valueColor = if (wifi.ssid != null) SignalCyan else InkSecondary,
      )

      if (wifi.ssid == null && !wifi.hasSsidPermission) {
        OutlinedButton(
          onClick = onRequestSsidPermission,
          modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("request_ssid_permission_button"),
          border = BorderStroke(1.dp, ObsidianOutline),
        ) {
          Text(stringResource(R.string.stage2_wifi_read_ssid), color = InkPrimary)
        }
      }
    } else {
      Text(
        text = stringResource(R.string.stage2_wifi_why),
        style = MaterialTheme.typography.bodyMedium,
        color = InkSecondary,
      )
      if (debugOverride) {
        Text(
          text = "Debug Fake Gateway active: you may continue without home Wi-Fi to test simulated pairing.",
          style = MaterialTheme.typography.bodyMedium,
          color = AmberPulse,
        )
      }
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      OutlinedButton(
        onClick = onRefreshWifi,
        modifier = Modifier
          .weight(1f)
          .minimumInteractiveComponentSize()
          .testTag("refresh_wifi_button"),
        border = BorderStroke(1.dp, ObsidianOutline),
      ) {
        Icon(
          imageVector = Icons.Rounded.Refresh,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
          tint = InkPrimary,
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(stringResource(R.string.stage2_wifi_refresh), color = InkPrimary)
      }

      Button(
        onClick = onContinue,
        enabled = canProceed,
        modifier = Modifier
          .weight(1.3f)
          .minimumInteractiveComponentSize()
          .testTag("wifi_continue_button"),
        colors = ButtonDefaults.buttonColors(
          containerColor = SignalCyan,
          contentColor = ObsidianCanvas,
          disabledContainerColor = ObsidianSurfaceBright,
          disabledContentColor = InkMuted,
        ),
      ) {
        Text(
          text = stringResource(R.string.stage2_wifi_continue),
          fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Step2CaptureCard(
  uiState: Stage2PairingUiState,
  onSelectCaptureMode: (PairingCaptureMode) -> Unit,
  onQrScanned: (String) -> Unit,
  onGatewayUrlChange: (String) -> Unit,
  onCodeChange: (String) -> Unit,
  onFingerprintChange: (String) -> Unit,
  onSubmitManualPair: () -> Unit,
  onBack: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    FilterChip(
      selected = uiState.captureMode == PairingCaptureMode.QrScan,
      onClick = { onSelectCaptureMode(PairingCaptureMode.QrScan) },
      modifier = Modifier
        .weight(1f)
        .minimumInteractiveComponentSize()
        .testTag("stage2_mode_qr"),
      label = { Text(stringResource(R.string.pair_tab_qr)) },
      leadingIcon = {
        Icon(
          imageVector = Icons.Rounded.QrCodeScanner,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
      },
      colors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = SignalCyanDim,
        selectedLabelColor = SignalCyan,
        selectedLeadingIconColor = SignalCyan,
        containerColor = ObsidianSurfaceVariant,
        labelColor = InkSecondary,
      ),
    )

    FilterChip(
      selected = uiState.captureMode == PairingCaptureMode.ManualCode,
      onClick = { onSelectCaptureMode(PairingCaptureMode.ManualCode) },
      modifier = Modifier
        .weight(1f)
        .minimumInteractiveComponentSize()
        .testTag("stage2_mode_manual"),
      label = { Text(stringResource(R.string.pair_tab_code)) },
      leadingIcon = {
        Icon(
          imageVector = Icons.Rounded.Pin,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
      },
      colors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = SignalCyanDim,
        selectedLabelColor = SignalCyan,
        selectedLeadingIconColor = SignalCyan,
        containerColor = ObsidianSurfaceVariant,
        labelColor = InkSecondary,
      ),
    )
  }

  if (uiState.captureMode == PairingCaptureMode.QrScan) {
    TelemetryCard {
      Text(
        text = stringResource(R.string.pair_qr_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = InkSecondary,
      )
      QrScannerBox(onQrScanned = onQrScanned)

      if (uiState.isDebugBuild && uiState.useDebugFakeGateway) {
        Text(
          text = "Debug QR test triggers",
          style = MaterialTheme.typography.labelSmall,
          color = AmberPulse,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
            onClick = {
              onQrScanned(
                """{"gateway_url":"https://192.168.1.50:8443","token":"482915","gateway_public_key_fingerprint":"sha256/47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=","expiry":4102444800}""",
              )
            },
            modifier = Modifier.minimumInteractiveComponentSize(),
          ) {
            Text("Simulate Valid QR", color = SignalCyan)
          }
          OutlinedButton(
            onClick = {
              onQrScanned(
                """{"gateway_url":"https://192.168.1.50:8443","token":"482915","gateway_public_key_fingerprint":"sha256/47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=","expiry":1577836800}""",
              )
            },
            modifier = Modifier.minimumInteractiveComponentSize(),
          ) {
            Text("Simulate Expired QR", color = AmberPulse)
          }
        }
      }
    }
  } else {
    TelemetryCard {
      Text(
        text = stringResource(R.string.stage2_gateway_url_label),
        style = MaterialTheme.typography.labelSmall,
        color = InkSecondary,
      )
      OutlinedTextField(
        value = uiState.manualGatewayUrl,
        onValueChange = onGatewayUrlChange,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("manual_gateway_url_input"),
        singleLine = true,
        textStyle = TelemetryMonoMedium.copy(color = InkPrimary),
        placeholder = { Text("https://192.168.1.50:8443", color = InkMuted) },
        colors = OutlinedTextFieldDefaults.colors(
          focusedBorderColor = SignalCyan,
          unfocusedBorderColor = ObsidianOutline,
          focusedContainerColor = ObsidianCanvas,
          unfocusedContainerColor = ObsidianCanvas,
        ),
      )

      Text(
        text = stringResource(R.string.pair_code_hint),
        style = MaterialTheme.typography.labelSmall,
        color = InkSecondary,
      )
      OutlinedTextField(
        value = uiState.manualCode,
        onValueChange = onCodeChange,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("manual_pairing_code_input"),
        singleLine = true,
        textStyle = TelemetryMonoLarge.copy(color = InkPrimary),
        placeholder = { Text("482915", style = TelemetryMonoLarge, color = InkMuted) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = OutlinedTextFieldDefaults.colors(
          focusedBorderColor = SignalCyan,
          unfocusedBorderColor = ObsidianOutline,
          focusedContainerColor = ObsidianCanvas,
          unfocusedContainerColor = ObsidianCanvas,
        ),
      )

      Text(
        text = stringResource(R.string.stage2_fingerprint_label),
        style = MaterialTheme.typography.labelSmall,
        color = InkSecondary,
      )
      OutlinedTextField(
        value = uiState.manualFingerprint,
        onValueChange = onFingerprintChange,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("manual_fingerprint_input"),
        singleLine = true,
        textStyle = TelemetryMonoMedium.copy(color = InkPrimary),
        placeholder = { Text("sha256/...", color = InkMuted) },
        colors = OutlinedTextFieldDefaults.colors(
          focusedBorderColor = SignalCyan,
          unfocusedBorderColor = ObsidianOutline,
          focusedContainerColor = ObsidianCanvas,
          unfocusedContainerColor = ObsidianCanvas,
        ),
      )

      if (uiState.isDebugBuild && uiState.useDebugFakeGateway) {
        Text(
          text = "Debug tokens: 482915=OK · 000000=Expired · 999999=CertMismatch · 111111=Unreachable",
          style = MaterialTheme.typography.labelSmall,
          color = AmberPulse,
        )
      }

      Button(
        onClick = onSubmitManualPair,
        modifier = Modifier
          .fillMaxWidth()
          .minimumInteractiveComponentSize()
          .testTag("manual_pair_submit_button"),
        colors = ButtonDefaults.buttonColors(
          containerColor = SignalCyan,
          contentColor = ObsidianCanvas,
        ),
      ) {
        Icon(
          imageVector = Icons.Rounded.Lock,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = stringResource(R.string.pair_submit_code_btn),
          fontWeight = FontWeight.SemiBold,
        )
      }
    }
  }

  OutlinedButton(
    onClick = onBack,
    modifier = Modifier
      .fillMaxWidth()
      .minimumInteractiveComponentSize()
      .testTag("stage2_back_to_wifi_button"),
    border = BorderStroke(1.dp, ObsidianOutline),
  ) {
    Icon(
      imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
      contentDescription = null,
      modifier = Modifier.size(18.dp),
      tint = InkPrimary,
    )
    Spacer(modifier = Modifier.width(8.dp))
    Text(stringResource(R.string.pair_back_btn), color = InkPrimary)
  }
}

@Composable
private fun PairingProgressCard(
  title: String,
  body: String,
) {
  TelemetryCard(borderColor = SignalCyan.copy(alpha = 0.5f)) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      CircularProgressIndicator(
        color = SignalCyan,
        trackColor = ObsidianSurfaceBright,
        modifier = Modifier.size(28.dp),
        strokeWidth = 3.dp,
      )
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium,
          color = InkPrimary,
        )
        Text(
          text = body,
          style = MaterialTheme.typography.bodyMedium,
          color = InkSecondary,
        )
      }
    }
  }
}

@Composable
private fun Step5SuccessCard(
  config: PairedGatewayConfig,
  devicePublicKey: String,
  onOpenSettings: () -> Unit,
  onRePair: () -> Unit,
) {
  TelemetryCard(borderColor = ElectricMint.copy(alpha = 0.55f)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.CheckCircle,
          contentDescription = stringResource(R.string.stage2_success_title),
          tint = ElectricMint,
        )
        Text(
          text = config.gatewayName,
          style = MaterialTheme.typography.titleLarge,
          color = InkPrimary,
        )
      }
      StatusPill(
        text = stringResource(R.string.pair_paired_badge),
        dotColor = ElectricMint,
        backgroundColor = ElectricMintDim.copy(alpha = 0.65f),
      )
    }

    DetailLine(label = stringResource(R.string.stage2_gateway_url_label), value = config.gatewayUrl)
    DetailLine(label = stringResource(R.string.pair_endpoint_label), value = config.endpoint)
    DetailLine(
      label = stringResource(R.string.pair_tunnel_ip_label),
      value = config.tunnelIp,
      valueColor = SignalCyan,
    )
    DetailLine(
      label = stringResource(R.string.stage2_dns_label),
      value = config.dnsServers.joinToString(", ").ifBlank { "None" },
    )
    DetailLine(label = stringResource(R.string.pair_gateway_key_label), value = config.gatewayPublicKey)
    DetailLine(label = stringResource(R.string.pair_pubkey_label), value = devicePublicKey)
    DetailLine(
      label = stringResource(R.string.stage2_fingerprint_pinned_label),
      value = config.gatewayFingerprint.ifBlank { "System CA Trust" },
    )
    DetailLine(
      label = stringResource(R.string.pair_session_expiry_label),
      value = config.sessionExpiresAtIso,
      valueColor = AmberPulse,
    )

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.small)
        .background(ElectricMintDim.copy(alpha = 0.4f))
        .border(1.dp, ElectricMint.copy(alpha = 0.35f), MaterialTheme.shapes.small)
        .padding(12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.Security,
        contentDescription = null,
        tint = ElectricMint,
        modifier = Modifier.size(18.dp),
      )
      Text(
        text = stringResource(R.string.pair_keystore_note),
        style = MaterialTheme.typography.bodyMedium,
        color = InkPrimary,
      )
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      OutlinedButton(
        onClick = onRePair,
        modifier = Modifier
          .weight(1f)
          .minimumInteractiveComponentSize()
          .testTag("stage2_repair_button"),
        border = BorderStroke(1.dp, ObsidianOutline),
      ) {
        Text(stringResource(R.string.stage2_pair_again), color = InkPrimary)
      }
      Button(
        onClick = onOpenSettings,
        modifier = Modifier
          .weight(1.2f)
          .minimumInteractiveComponentSize()
          .testTag("stage2_open_settings_button"),
        colors = ButtonDefaults.buttonColors(
          containerColor = SignalCyan,
          contentColor = ObsidianCanvas,
        ),
      ) {
        Text(
          text = stringResource(R.string.stage2_open_settings),
          fontWeight = FontWeight.SemiBold,
        )
      }
    }
  }
}

@Composable
private fun DetailLine(
  label: String,
  value: String,
  valueColor: Color = InkPrimary,
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(10.dp))
      .background(ObsidianSurfaceBright.copy(alpha = 0.65f))
      .padding(horizontal = 12.dp, vertical = 10.dp),
    verticalArrangement = Arrangement.spacedBy(3.dp),
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = InkMuted,
    )
    Text(
      text = value,
      style = TelemetryMonoMedium,
      color = valueColor,
    )
  }
}
