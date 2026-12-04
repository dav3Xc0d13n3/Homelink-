package com.example.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.PreviewModeBadge
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryCard
import com.example.ui.preview.HomeLinkPreviewUiState
import com.example.ui.preview.PairingMethod
import com.example.ui.preview.PairingStep
import com.example.ui.preview.formatCountdown
import com.example.ui.theme.AmberPulse
import com.example.ui.theme.AmberPulseDim
import com.example.ui.theme.CrimsonCoral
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
fun PairingWizardScreen(
  uiState: HomeLinkPreviewUiState,
  onSelectMethod: (PairingMethod) -> Unit,
  onCodeChange: (String) -> Unit,
  onSimulateQr: () -> Unit,
  onSubmitCode: () -> Unit,
  onBackToCapture: () -> Unit,
  onCompletePairing: () -> Unit,
  onRevokePairing: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val scrollState = rememberScrollState()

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
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = stringResource(R.string.pair_title),
            style = MaterialTheme.typography.headlineMedium,
            color = InkPrimary,
          )
          PreviewModeBadge()
        }
      }

      Text(
        text = stringResource(R.string.pair_subtitle),
        style = MaterialTheme.typography.bodyMedium,
        color = InkSecondary,
      )

      // 3-Step Horizontal Stepper
      PairingStepStrip(currentStep = uiState.pairing.step)

      when (uiState.pairing.step) {
        PairingStep.Capture -> {
          PairingCaptureStep(
            uiState = uiState,
            onSelectMethod = onSelectMethod,
            onCodeChange = onCodeChange,
            onSimulateQr = onSimulateQr,
            onSubmitCode = onSubmitCode,
          )
        }
        PairingStep.KeyExchange -> {
          PairingKeyExchangeStep(
            uiState = uiState,
            onBack = onBackToCapture,
            onComplete = onCompletePairing,
          )
        }
        PairingStep.Paired -> {
          PairingSummaryStep(
            uiState = uiState,
            onRevoke = onRevokePairing,
          )
        }
      }

      Spacer(modifier = Modifier.height(8.dp))
    }
  }
}

@Composable
private fun PairingStepStrip(currentStep: PairingStep) {
  val steps = listOf(
    PairingStep.Capture to stringResource(R.string.pair_step_capture),
    PairingStep.KeyExchange to stringResource(R.string.pair_step_exchange),
    PairingStep.Paired to stringResource(R.string.pair_step_paired),
  )

  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    steps.forEach { (step, label) ->
      val isActive = step == currentStep
      val isCompleted = step.ordinal < currentStep.ordinal
      val borderColor = when {
        isActive -> SignalCyan
        isCompleted -> ElectricMint.copy(alpha = 0.6f)
        else -> ObsidianOutline
      }
      val bg = when {
        isActive -> SignalCyanDim.copy(alpha = 0.55f)
        isCompleted -> ElectricMintDim.copy(alpha = 0.35f)
        else -> ObsidianSurfaceVariant
      }
      val textColor = when {
        isActive -> SignalCyan
        isCompleted -> ElectricMint
        else -> InkMuted
      }

      Surface(
        modifier = Modifier.weight(1f),
        shape = MaterialTheme.shapes.small,
        color = bg,
        border = BorderStroke(1.dp, borderColor),
      ) {
        Text(
          text = label,
          style = MaterialTheme.typography.labelSmall,
          color = textColor,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
        )
      }
    }
  }
}

@Composable
private fun PairingCaptureStep(
  uiState: HomeLinkPreviewUiState,
  onSelectMethod: (PairingMethod) -> Unit,
  onCodeChange: (String) -> Unit,
  onSimulateQr: () -> Unit,
  onSubmitCode: () -> Unit,
) {
  // Method selector chips
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    FilterChip(
      selected = uiState.pairing.method == PairingMethod.QrCode,
      onClick = { onSelectMethod(PairingMethod.QrCode) },
      modifier = Modifier
        .weight(1f)
        .minimumInteractiveComponentSize()
        .testTag("pair_method_qr"),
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
      selected = uiState.pairing.method == PairingMethod.SixDigitCode,
      onClick = { onSelectMethod(PairingMethod.SixDigitCode) },
      modifier = Modifier
        .weight(1f)
        .minimumInteractiveComponentSize()
        .testTag("pair_method_code"),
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

  if (uiState.pairing.method == PairingMethod.QrCode) {
    QrPreviewCard(onSimulateQr = onSimulateQr)
  } else {
    CodeEntryCard(
      codeInput = uiState.pairing.codeInput,
      ttlSeconds = uiState.pairing.codeTtlSeconds,
      inlineError = uiState.pairing.inlineError,
      onCodeChange = onCodeChange,
      onSubmitCode = onSubmitCode,
    )
  }
}

@Composable
private fun QrPreviewCard(onSimulateQr: () -> Unit) {
  val infiniteTransition = rememberInfiniteTransition(label = "qrScan")
  val scanLineY by infiniteTransition.animateFloat(
    initialValue = 0.15f,
    targetValue = 0.85f,
    animationSpec = infiniteRepeatable(
      animation = tween(1900, easing = LinearEasing),
      repeatMode = RepeatMode.Reverse,
    ),
    label = "scanLineY",
  )

  TelemetryCard {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(210.dp)
        .clip(MaterialTheme.shapes.medium)
        .background(ObsidianCanvas)
        .border(1.dp, ObsidianOutline, MaterialTheme.shapes.medium),
      contentAlignment = Alignment.Center,
    ) {
      Canvas(modifier = Modifier.fillMaxSize()) {
        val pad = 28.dp.toPx()
        val cornerLen = 24.dp.toPx()
        val w = size.width
        val h = size.height
        val stroke = 3.dp.toPx()

        // Top-left bracket
        drawLine(SignalCyan, Offset(pad, pad), Offset(pad + cornerLen, pad), stroke, StrokeCap.Round)
        drawLine(SignalCyan, Offset(pad, pad), Offset(pad, pad + cornerLen), stroke, StrokeCap.Round)
        // Top-right bracket
        drawLine(SignalCyan, Offset(w - pad, pad), Offset(w - pad - cornerLen, pad), stroke, StrokeCap.Round)
        drawLine(SignalCyan, Offset(w - pad, pad), Offset(w - pad, pad + cornerLen), stroke, StrokeCap.Round)
        // Bottom-left bracket
        drawLine(SignalCyan, Offset(pad, h - pad), Offset(pad + cornerLen, h - pad), stroke, StrokeCap.Round)
        drawLine(SignalCyan, Offset(pad, h - pad), Offset(pad, h - pad - cornerLen), stroke, StrokeCap.Round)
        // Bottom-right bracket
        drawLine(SignalCyan, Offset(w - pad, h - pad), Offset(w - pad - cornerLen, h - pad), stroke, StrokeCap.Round)
        drawLine(SignalCyan, Offset(w - pad, h - pad), Offset(w - pad, h - pad - cornerLen), stroke, StrokeCap.Round)

        // Animated laser scan line
        val yPos = h * scanLineY
        drawLine(
          color = SignalCyan.copy(alpha = 0.75f),
          start = Offset(pad + 8.dp.toPx(), yPos),
          end = Offset(w - pad - 8.dp.toPx(), yPos),
          strokeWidth = 2.dp.toPx(),
        )
      }

      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(horizontal = 36.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.QrCodeScanner,
          contentDescription = stringResource(R.string.pair_tab_qr),
          tint = SignalCyan.copy(alpha = 0.8f),
          modifier = Modifier.size(36.dp),
        )
        Text(
          text = "Camera Scanner Preview",
          style = MaterialTheme.typography.titleMedium,
          color = InkPrimary,
        )
        Text(
          text = stringResource(R.string.pair_qr_hint),
          style = MaterialTheme.typography.bodyMedium,
          color = InkSecondary,
        )
      }
    }

    Button(
      onClick = onSimulateQr,
      modifier = Modifier
        .fillMaxWidth()
        .minimumInteractiveComponentSize()
        .testTag("simulate_qr_button"),
      colors = ButtonDefaults.buttonColors(
        containerColor = SignalCyan,
        contentColor = ObsidianCanvas,
      ),
    ) {
      Text(
        text = stringResource(R.string.pair_simulate_qr_btn),
        fontWeight = FontWeight.SemiBold,
      )
    }
  }
}

@Composable
private fun CodeEntryCard(
  codeInput: String,
  ttlSeconds: Int,
  inlineError: String?,
  onCodeChange: (String) -> Unit,
  onSubmitCode: () -> Unit,
) {
  TelemetryCard {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = stringResource(R.string.pair_tab_code),
        style = MaterialTheme.typography.titleMedium,
        color = InkPrimary,
      )
      StatusPill(
        text = stringResource(R.string.pair_code_ttl_fmt, formatCountdown(ttlSeconds)),
        dotColor = AmberPulse,
        backgroundColor = AmberPulseDim.copy(alpha = 0.65f),
      )
    }

    Text(
      text = stringResource(R.string.pair_code_hint),
      style = MaterialTheme.typography.bodyMedium,
      color = InkSecondary,
    )

    OutlinedTextField(
      value = codeInput,
      onValueChange = onCodeChange,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("pairing_code_input"),
      singleLine = true,
      textStyle = TelemetryMonoLarge.copy(color = InkPrimary),
      placeholder = {
        Text(
          text = "482915",
          style = TelemetryMonoLarge,
          color = InkMuted,
        )
      },
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
      isError = inlineError != null,
      colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = SignalCyan,
        unfocusedBorderColor = ObsidianOutline,
        errorBorderColor = CrimsonCoral,
        focusedContainerColor = ObsidianCanvas,
        unfocusedContainerColor = ObsidianCanvas,
      ),
    )

    if (inlineError != null) {
      Text(
        text = inlineError,
        style = MaterialTheme.typography.bodyMedium,
        color = CrimsonCoral,
        modifier = Modifier.testTag("pairing_code_error"),
      )
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      OutlinedButton(
        onClick = { onCodeChange("482915") },
        modifier = Modifier
          .weight(1f)
          .minimumInteractiveComponentSize()
          .testTag("fill_valid_mock_code"),
        border = BorderStroke(1.dp, ObsidianOutline),
      ) {
        Text("Fill 482915", color = InkSecondary)
      }
      OutlinedButton(
        onClick = { onCodeChange("000000") },
        modifier = Modifier
          .weight(1f)
          .minimumInteractiveComponentSize()
          .testTag("fill_invalid_mock_code"),
        border = BorderStroke(1.dp, ObsidianOutline),
      ) {
        Text("Test Expired (000000)", color = AmberPulse)
      }
    }

    Button(
      onClick = onSubmitCode,
      modifier = Modifier
        .fillMaxWidth()
        .minimumInteractiveComponentSize()
        .testTag("submit_pairing_code_button"),
      colors = ButtonDefaults.buttonColors(
        containerColor = SignalCyan,
        contentColor = ObsidianCanvas,
      ),
    ) {
      Text(
        text = stringResource(R.string.pair_submit_code_btn),
        fontWeight = FontWeight.SemiBold,
      )
    }
  }
}

@Composable
private fun PairingKeyExchangeStep(
  uiState: HomeLinkPreviewUiState,
  onBack: () -> Unit,
  onComplete: () -> Unit,
) {
  TelemetryCard(borderColor = SignalCyan.copy(alpha = 0.45f)) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.Key,
        contentDescription = null,
        tint = SignalCyan,
      )
      Text(
        text = stringResource(R.string.pair_exchange_title),
        style = MaterialTheme.typography.titleMedium,
        color = InkPrimary,
      )
    }

    KeyDetailBlock(
      label = stringResource(R.string.pair_pubkey_label),
      value = uiState.gateway.devicePublicKey,
      valueColor = SignalCyan,
    )

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.small)
        .background(ElectricMintDim.copy(alpha = 0.45f))
        .border(1.dp, ElectricMint.copy(alpha = 0.35f), MaterialTheme.shapes.small)
        .padding(12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.Security,
        contentDescription = null,
        tint = ElectricMint,
        modifier = Modifier.size(20.dp),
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
        onClick = onBack,
        modifier = Modifier
          .weight(1f)
          .minimumInteractiveComponentSize()
          .testTag("pair_back_button"),
        border = BorderStroke(1.dp, ObsidianOutline),
      ) {
        Text(stringResource(R.string.pair_back_btn), color = InkPrimary)
      }
      Button(
        onClick = onComplete,
        modifier = Modifier
          .weight(1.6f)
          .minimumInteractiveComponentSize()
          .testTag("pair_complete_button"),
        colors = ButtonDefaults.buttonColors(
          containerColor = SignalCyan,
          contentColor = ObsidianCanvas,
        ),
      ) {
        Text(
          text = stringResource(R.string.pair_confirm_btn),
          fontWeight = FontWeight.SemiBold,
        )
      }
    }
  }
}

@Composable
private fun PairingSummaryStep(
  uiState: HomeLinkPreviewUiState,
  onRevoke: () -> Unit,
) {
  TelemetryCard(borderColor = ElectricMint.copy(alpha = 0.45f)) {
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
          contentDescription = null,
          tint = ElectricMint,
        )
        Text(
          text = uiState.gateway.gatewayName,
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

    KeyDetailBlock(
      label = stringResource(R.string.pair_endpoint_label),
      value = uiState.gateway.endpoint,
    )
    KeyDetailBlock(
      label = stringResource(R.string.pair_tunnel_ip_label),
      value = uiState.gateway.tunnelIp,
      valueColor = SignalCyan,
    )
    KeyDetailBlock(
      label = stringResource(R.string.pair_gateway_key_label),
      value = uiState.gateway.gatewayPublicKey,
    )
    KeyDetailBlock(
      label = stringResource(R.string.pair_pubkey_label),
      value = uiState.gateway.devicePublicKey,
    )

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.small)
        .background(ObsidianSurfaceVariant)
        .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.Timer,
          contentDescription = null,
          tint = AmberPulse,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = stringResource(R.string.pair_session_expiry_label),
          style = MaterialTheme.typography.bodyMedium,
          color = InkSecondary,
        )
      }
      Text(
        text = uiState.gateway.sessionExpiry,
        style = TelemetryMonoMedium,
        color = InkPrimary,
      )
    }

    OutlinedButton(
      onClick = onRevoke,
      modifier = Modifier
        .fillMaxWidth()
        .minimumInteractiveComponentSize()
        .testTag("revoke_pairing_button"),
      border = BorderStroke(1.dp, CrimsonCoral.copy(alpha = 0.65f)),
      colors = ButtonDefaults.outlinedButtonColors(contentColor = CrimsonCoral),
    ) {
      Icon(
        imageVector = Icons.Rounded.LinkOff,
        contentDescription = null,
        modifier = Modifier.size(18.dp),
      )
      Spacer(modifier = Modifier.width(8.dp))
      Text(text = stringResource(R.string.pair_revoke_btn))
    }
  }

  TelemetryCard {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.VpnKey,
        contentDescription = null,
        tint = SignalCyan,
      )
      Text(
        text = "Zero Manual Config Import",
        style = MaterialTheme.typography.titleMedium,
        color = InkPrimary,
      )
    }
    Text(
      text = "Keys are generated on-device and kept inside Android Keystore. Stage 2 implements real Curve25519 keygen and EncryptedSharedPreferences storage.",
      style = MaterialTheme.typography.bodyMedium,
      color = InkSecondary,
    )
  }
}

@Composable
private fun KeyDetailBlock(
  label: String,
  value: String,
  valueColor: androidx.compose.ui.graphics.Color = InkPrimary,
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
