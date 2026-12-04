package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.lowdata.AccountingTimeframe
import com.example.lowdata.DataAccountingSnapshot
import com.example.lowdata.LowDataConnectConfig
import com.example.pairing.PairedGatewayConfig
import com.example.ui.components.HomeLinkLogoMark
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryCard
import com.example.ui.preview.formatBytes
import com.example.ui.preview.formatDuration
import com.example.ui.theme.AmberPulse
import com.example.ui.theme.AmberPulseDim
import com.example.ui.theme.CrimsonCoral
import com.example.ui.theme.CrimsonCoralDim
import com.example.ui.theme.ElectricMint
import com.example.ui.theme.IceBlue
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.ObsidianSurfaceVariant
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalCyanDim
import com.example.ui.theme.TelemetryMonoLarge
import com.example.ui.theme.TelemetryMonoMedium
import com.example.vpn.TunnelConnectionState
import com.example.vpn.TunnelTelemetrySnapshot

@Composable
fun HomeScreen(
  telemetry: TunnelTelemetrySnapshot,
  pairedGateway: PairedGatewayConfig?,
  lowDataConfig: LowDataConnectConfig,
  accounting: DataAccountingSnapshot,
  onToggleConnection: () -> Unit,
  onOpenPairing: () -> Unit,
  onOpenDiagnostics: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val scrollState = rememberScrollState()
  var selectedTimeframe by remember { mutableStateOf(AccountingTimeframe.SESSION) }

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
      // Header bar: Logo + Title + Always-On/Lockdown + Real Network Type
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          HomeLinkLogoMark(
            size = 40.dp,
            accentColor = when (telemetry.state) {
              TunnelConnectionState.CONNECTED -> SignalCyan
              TunnelConnectionState.ERROR -> CrimsonCoral
              TunnelConnectionState.CHECKING_GATEWAY,
              TunnelConnectionState.HANDSHAKING,
              TunnelConnectionState.VERIFYING_INTERNET -> AmberPulse
              TunnelConnectionState.IDLE -> SignalCyan.copy(alpha = 0.8f)
            },
          )
          Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              text = stringResource(R.string.app_name),
              style = MaterialTheme.typography.titleLarge,
              color = InkPrimary,
            )
            Text(
              text = when {
                telemetry.isLockdownEnabled -> "WireGuard · Lockdown VPN"
                telemetry.isAlwaysOn -> "WireGuard · Always-On VPN"
                else -> "WireGuard Home Tunnel"
              },
              style = MaterialTheme.typography.labelSmall,
              color = if (telemetry.isAlwaysOn || telemetry.isLockdownEnabled) SignalCyan else InkSecondary,
            )
          }
        }

        StatusPill(
          text = telemetry.networkType,
          dotColor = if (telemetry.networkType.equals("Offline", ignoreCase = true)) CrimsonCoral else IceBlue,
          backgroundColor = ObsidianSurfaceVariant,
          modifier = Modifier.testTag("network_type_pill"),
        )
      }

      // Low Data & Neutral Network Profile Indicator
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        StatusPill(
          text = if (lowDataConfig.lowDataEnabled) "Low Data Connect · KA ${telemetry.keepaliveSeconds}s" else "Standard Keepalive · 25s",
          dotColor = if (lowDataConfig.lowDataEnabled) ElectricMint else InkSecondary,
          backgroundColor = ObsidianSurfaceVariant,
        )
        StatusPill(
          text = lowDataConfig.displayProfileLabel(),
          dotColor = IceBlue,
          backgroundColor = ObsidianSurfaceVariant,
        )
      }

      telemetry.statusNote?.let { note ->
        TelemetryCard(
          borderColor = AmberPulse.copy(alpha = 0.45f),
          containerColor = AmberPulseDim.copy(alpha = 0.25f),
        ) {
          Text(
            text = note,
            style = MaterialTheme.typography.bodyMedium,
            color = InkPrimary,
          )
        }
      }

      // Hero Connect Dial Section
      if (pairedGateway == null) {
        UnpairedHeroCard(onOpenPairing = onOpenPairing)
      } else {
        HeroConnectSection(
          telemetry = telemetry,
          onToggleConnection = onToggleConnection,
        )
      }

      // Unified Tunnel Error Card (Stage 4 + Stage 5 mapping)
      if (telemetry.state == TunnelConnectionState.ERROR && telemetry.error != null) {
        val err = telemetry.error
        TelemetryCard(
          borderColor = CrimsonCoral.copy(alpha = 0.6f),
          containerColor = CrimsonCoralDim.copy(alpha = 0.35f),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.ErrorOutline,
              contentDescription = err.title,
              tint = CrimsonCoral,
            )
            Text(
              text = err.title,
              style = MaterialTheme.typography.titleMedium,
              color = CrimsonCoral,
              modifier = Modifier.testTag("home_tunnel_error_title"),
            )
          }
          Text(
            text = "${stringResource(R.string.error_likely_cause_label)}: ${err.likelyCause}",
            style = MaterialTheme.typography.bodyMedium,
            color = InkPrimary,
          )
          if (!telemetry.errorDetail.isNullOrBlank()) {
            Text(
              text = telemetry.errorDetail,
              style = MaterialTheme.typography.labelMedium,
              color = CrimsonCoral,
            )
          }
          Text(
            text = "${stringResource(R.string.error_suggested_fix_label)}: ${err.suggestedFix}",
            style = MaterialTheme.typography.bodyMedium,
            color = InkSecondary,
          )
          OutlinedButton(
            onClick = onOpenDiagnostics,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("view_diagnostics_button"),
            border = BorderStroke(1.dp, CrimsonCoral.copy(alpha = 0.7f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = CrimsonCoral),
          ) {
            Icon(
              imageVector = Icons.Rounded.NetworkCheck,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = stringResource(R.string.home_view_diagnostics_btn))
          }
        }
      }

      // Paired Home Gateway Card (live from Keystore)
      if (pairedGateway != null) {
        TelemetryCard(
          borderColor = if (telemetry.state == TunnelConnectionState.CONNECTED) SignalCyan.copy(alpha = 0.4f) else ObsidianOutline,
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
                imageVector = Icons.Rounded.Router,
                contentDescription = stringResource(R.string.home_gateway_card_title),
                tint = SignalCyan,
              )
              Column {
                Text(
                  text = pairedGateway.gatewayName,
                  style = MaterialTheme.typography.titleMedium,
                  color = InkPrimary,
                )
                Text(
                  text = when (telemetry.state) {
                    TunnelConnectionState.CONNECTED -> {
                      val age = telemetry.lastHandshakeAgeSeconds?.let { "${it}s ago" } ?: "active"
                      "Handshake: $age"
                    }
                    TunnelConnectionState.CHECKING_GATEWAY,
                    TunnelConnectionState.HANDSHAKING,
                    TunnelConnectionState.VERIFYING_INTERNET -> "Establishing WireGuard session…"
                    TunnelConnectionState.ERROR -> telemetry.error?.title ?: "Tunnel halted"
                    TunnelConnectionState.IDLE -> "Ready to connect"
                  },
                  style = MaterialTheme.typography.bodyMedium,
                  color = if (telemetry.state == TunnelConnectionState.CONNECTED) ElectricMint else InkSecondary,
                )
              }
            }
            StatusPill(
              text = if (telemetry.state == TunnelConnectionState.CONNECTED) "Handshake OK" else "Standby",
              dotColor = if (telemetry.state == TunnelConnectionState.CONNECTED) ElectricMint else InkSecondary,
              backgroundColor = ObsidianSurfaceVariant,
            )
          }

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(MaterialTheme.shapes.small)
              .background(ObsidianSurfaceVariant)
              .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = stringResource(R.string.pair_endpoint_label),
                style = MaterialTheme.typography.labelSmall,
                color = InkMuted,
              )
              Text(
                text = pairedGateway.endpoint,
                style = TelemetryMonoMedium,
                color = InkPrimary,
              )
            }
            Column(
              horizontalAlignment = Alignment.End,
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Text(
                text = stringResource(R.string.pair_tunnel_ip_label),
                style = MaterialTheme.typography.labelSmall,
                color = InkMuted,
              )
              Text(
                text = pairedGateway.tunnelIp,
                style = TelemetryMonoMedium,
                color = SignalCyan,
              )
            }
          }
        }
      }

      // Live Telemetry Grid: Duration/Latency & Throughput
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        MetricTileCard(
          modifier = Modifier.weight(1f),
          icon = Icons.Rounded.Timer,
          iconTint = IceBlue,
          label = stringResource(R.string.home_label_duration),
          value = formatDuration(telemetry.durationSeconds),
          subtitle = telemetry.latencyMs?.let { "Gateway ping ${it} ms" } ?: "Gateway ping --",
        )
        MetricTileCard(
          modifier = Modifier.weight(1f),
          icon = Icons.Rounded.Speed,
          iconTint = SignalCyan,
          label = stringResource(R.string.home_label_speed),
          value = if (telemetry.state == TunnelConnectionState.CONNECTED) {
            "↓ %.1f Mbps".format(telemetry.rxSpeedMbps)
          } else {
            "0.0 Mbps"
          },
          subtitle = if (telemetry.state == TunnelConnectionState.CONNECTED) {
            "↑ %.1f Mbps".format(telemetry.txSpeedMbps)
          } else {
            "Idle"
          },
        )
      }

      // Live Tunnel Data vs Routed Data Counters (separate)
      val periodSummary = when (selectedTimeframe) {
        AccountingTimeframe.SESSION -> accounting.session
        AccountingTimeframe.TODAY -> accounting.today
        AccountingTimeframe.MONTH -> accounting.month
      }
      val displayRouted = if (selectedTimeframe == AccountingTimeframe.SESSION && telemetry.routedBytes > periodSummary.totalRoutedDataBytes) {
        telemetry.routedBytes
      } else {
        periodSummary.totalRoutedDataBytes
      }
      val displayTunnel = if (selectedTimeframe == AccountingTimeframe.SESSION && telemetry.overheadBytes > periodSummary.totalTunnelDataBytes) {
        telemetry.overheadBytes
      } else {
        periodSummary.totalTunnelDataBytes
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        MetricTileCard(
          modifier = Modifier.weight(1f).testTag("home_routed_data_card"),
          icon = Icons.Rounded.ArrowDownward,
          iconTint = ElectricMint,
          label = "Routed data",
          value = formatBytes(displayRouted),
          subtitle = "App traffic · ↓ ${formatBytes(telemetry.rxBytes)} / ↑ ${formatBytes(telemetry.txBytes)}",
        )
        MetricTileCard(
          modifier = Modifier.weight(1f).testTag("home_tunnel_data_card"),
          icon = Icons.Rounded.ArrowUpward,
          iconTint = AmberPulse,
          label = "Tunnel data",
          value = formatBytes(displayTunnel),
          subtitle = "Handshake, keepalive & control calls",
        )
      }

      // Split by Network Type (Mobile Estimated vs Wi-Fi) and Session / Today / Month
      TelemetryCard {
        Text(
          text = "Data Accounting by Network",
          style = MaterialTheme.typography.titleMedium,
          color = InkPrimary,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          AccountingTimeframe.entries.forEach { tf ->
            val selected = selectedTimeframe == tf
            FilterChip(
              selected = selected,
              onClick = { selectedTimeframe = tf },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("accounting_tf_${tf.name.lowercase()}"),
              label = { Text(tf.label, style = MaterialTheme.typography.labelSmall) },
              colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = SignalCyanDim,
                selectedLabelColor = SignalCyan,
                containerColor = ObsidianSurfaceVariant,
                labelColor = InkSecondary,
              ),
            )
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Column(
            modifier = Modifier
              .weight(1f)
              .clip(MaterialTheme.shapes.small)
              .background(ObsidianSurfaceVariant)
              .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = "Mobile (Estimated)",
              style = MaterialTheme.typography.labelMedium,
              color = AmberPulse,
            )
            Text(
              text = formatBytes(periodSummary.mobile.estimatedTotalBytes),
              style = TelemetryMonoLarge,
              color = InkPrimary,
            )
            Text(
              text = "Routed ${formatBytes(periodSummary.mobile.routedDataBytes)} · Tunnel ${formatBytes(periodSummary.mobile.tunnelDataBytes)}",
              style = MaterialTheme.typography.labelSmall,
              color = InkSecondary,
            )
            Text(
              text = "+${formatBytes(periodSummary.mobile.encapsulationOverheadBytes)} UDP/WG header est.",
              style = MaterialTheme.typography.labelSmall,
              color = InkMuted,
            )
          }

          Column(
            modifier = Modifier
              .weight(1f)
              .clip(MaterialTheme.shapes.small)
              .background(ObsidianSurfaceVariant)
              .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = "Wi-Fi",
              style = MaterialTheme.typography.labelMedium,
              color = IceBlue,
            )
            Text(
              text = formatBytes(periodSummary.wifi.routedDataBytes + periodSummary.wifi.tunnelDataBytes),
              style = TelemetryMonoLarge,
              color = InkPrimary,
            )
            Text(
              text = "Routed ${formatBytes(periodSummary.wifi.routedDataBytes)} · Tunnel ${formatBytes(periodSummary.wifi.tunnelDataBytes)}",
              style = MaterialTheme.typography.labelSmall,
              color = InkSecondary,
            )
            Text(
              text = "+${formatBytes(periodSummary.wifi.encapsulationOverheadBytes)} WG framing",
              style = MaterialTheme.typography.labelSmall,
              color = InkMuted,
            )
          }
        }

        Text(
          text = stringResource(R.string.home_data_relay_note),
          style = MaterialTheme.typography.labelSmall,
          color = InkSecondary,
        )
      }

      // Honest Carrier Data Explainer Card (Static)
      TelemetryCard(borderColor = ObsidianOutline) {
        Row(
          verticalAlignment = Alignment.Top,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.Info,
            contentDescription = null,
            tint = IceBlue,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text = stringResource(R.string.home_data_disclaimer),
            style = MaterialTheme.typography.bodyMedium,
            color = InkSecondary,
          )
        }
      }

      OutlinedButton(
        onClick = onOpenDiagnostics,
        modifier = Modifier
          .fillMaxWidth()
          .minimumInteractiveComponentSize()
          .testTag("home_open_diagnostics_button"),
        border = BorderStroke(1.dp, ObsidianOutline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = InkPrimary),
      ) {
        Icon(
          imageVector = Icons.Rounded.NetworkCheck,
          contentDescription = null,
          tint = SignalCyan,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = stringResource(R.string.home_view_diagnostics_btn))
      }

      Spacer(modifier = Modifier.height(8.dp))
    }
  }
}

@Composable
private fun HeroConnectSection(
  telemetry: TunnelTelemetrySnapshot,
  onToggleConnection: () -> Unit,
) {
  val accentColor by animateColorAsState(
    targetValue = when (telemetry.state) {
      TunnelConnectionState.CONNECTED -> SignalCyan
      TunnelConnectionState.CHECKING_GATEWAY,
      TunnelConnectionState.HANDSHAKING,
      TunnelConnectionState.VERIFYING_INTERNET -> AmberPulse
      TunnelConnectionState.ERROR -> CrimsonCoral
      TunnelConnectionState.IDLE -> InkMuted
    },
    animationSpec = tween(320),
    label = "tunnelAccent",
  )

  val infiniteTransition = rememberInfiniteTransition(label = "dialPulse")
  val sweepRotation by infiniteTransition.animateFloat(
    initialValue = 0f,
    targetValue = 360f,
    animationSpec = infiniteRepeatable(
      animation = tween(1400, easing = LinearEasing),
      repeatMode = RepeatMode.Restart,
    ),
    label = "sweepRotation",
  )
  val haloPulse by infiniteTransition.animateFloat(
    initialValue = 0.88f,
    targetValue = 1.0f,
    animationSpec = infiniteRepeatable(
      animation = tween(1800, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Reverse,
    ),
    label = "haloPulse",
  )

  val interactionSource = remember { MutableInteractionSource() }
  val isPressed by interactionSource.collectIsPressedAsState()
  val scale by animateFloatAsState(
    targetValue = if (isPressed) 0.96f else 1f,
    animationSpec = spring(stiffness = Spring.StiffnessMedium),
    label = "dialPressScale",
  )

  val isConnecting = telemetry.state == TunnelConnectionState.CHECKING_GATEWAY ||
    telemetry.state == TunnelConnectionState.HANDSHAKING ||
    telemetry.state == TunnelConnectionState.VERIFYING_INTERNET

  val statusText = when (telemetry.state) {
    TunnelConnectionState.IDLE -> stringResource(R.string.home_status_disconnected)
    TunnelConnectionState.CHECKING_GATEWAY -> stringResource(R.string.home_status_checking)
    TunnelConnectionState.HANDSHAKING -> stringResource(R.string.home_status_handshaking)
    TunnelConnectionState.VERIFYING_INTERNET -> stringResource(R.string.home_status_verifying)
    TunnelConnectionState.CONNECTED -> stringResource(R.string.home_status_connected)
    TunnelConnectionState.ERROR -> stringResource(R.string.home_status_error)
  }

  val actionLabel = when (telemetry.state) {
    TunnelConnectionState.CONNECTED,
    TunnelConnectionState.CHECKING_GATEWAY,
    TunnelConnectionState.HANDSHAKING,
    TunnelConnectionState.VERIFYING_INTERNET -> {
      if (telemetry.isAlwaysOn || telemetry.isLockdownEnabled) {
        "Always-On"
      } else {
        stringResource(R.string.home_disconnect_action)
      }
    }
    TunnelConnectionState.IDLE,
    TunnelConnectionState.ERROR -> stringResource(R.string.home_connect_action)
  }

  val buttonEnabled = !((telemetry.isAlwaysOn || telemetry.isLockdownEnabled) &&
    telemetry.state == TunnelConnectionState.CONNECTED)

  TelemetryCard(
    borderColor = accentColor.copy(alpha = 0.35f),
    containerColor = ObsidianSurface,
  ) {
    Column(
      modifier = Modifier.fillMaxWidth(),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Box(
        modifier = Modifier
          .size(196.dp)
          .scale(scale)
          .clip(CircleShape)
          .clickable(
            enabled = buttonEnabled,
            interactionSource = interactionSource,
            indication = null,
            role = Role.Button,
            onClick = onToggleConnection,
          )
          .minimumInteractiveComponentSize()
          .testTag("connect_tunnel_button")
          .semantics { contentDescription = "$actionLabel ($statusText)" },
        contentAlignment = Alignment.Center,
      ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
          val diameter = size.minDimension
          val center = Offset(size.width / 2f, size.height / 2f)

          drawCircle(
            brush = Brush.radialGradient(
              colors = listOf(
                accentColor.copy(alpha = if (telemetry.state == TunnelConnectionState.CONNECTED) 0.22f * haloPulse else 0.10f),
                Color.Transparent,
              ),
              center = center,
              radius = diameter * 0.52f,
            ),
          )

          val outerInset = 12.dp.toPx()
          drawArc(
            color = ObsidianOutline,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(outerInset, outerInset),
            size = Size(diameter - outerInset * 2, diameter - outerInset * 2),
            style = Stroke(width = 3.dp.toPx()),
          )

          if (isConnecting) {
            drawArc(
              color = accentColor,
              startAngle = sweepRotation,
              sweepAngle = 110f,
              useCenter = false,
              topLeft = Offset(outerInset, outerInset),
              size = Size(diameter - outerInset * 2, diameter - outerInset * 2),
              style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
            )
          } else if (telemetry.state == TunnelConnectionState.CONNECTED || telemetry.state == TunnelConnectionState.ERROR) {
            drawArc(
              color = accentColor,
              startAngle = -90f,
              sweepAngle = 360f,
              useCenter = false,
              topLeft = Offset(outerInset, outerInset),
              size = Size(diameter - outerInset * 2, diameter - outerInset * 2),
              style = Stroke(width = 3.5.dp.toPx()),
            )
          }

          drawCircle(
            color = ObsidianSurfaceBright,
            radius = diameter * 0.36f,
            center = center,
          )
          drawCircle(
            color = accentColor.copy(alpha = 0.45f),
            radius = diameter * 0.36f,
            center = center,
            style = Stroke(width = 1.5.dp.toPx()),
          )
        }

        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.PowerSettingsNew,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(34.dp),
          )
          Text(
            text = actionLabel.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = InkPrimary,
          )
        }
      }

      AnimatedContent(targetState = statusText, label = "statusHeadline") { headline ->
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = when (telemetry.state) {
              TunnelConnectionState.CONNECTED -> Icons.Rounded.CheckCircle
              TunnelConnectionState.ERROR -> Icons.Rounded.ErrorOutline
              TunnelConnectionState.CHECKING_GATEWAY,
              TunnelConnectionState.HANDSHAKING,
              TunnelConnectionState.VERIFYING_INTERNET -> Icons.Rounded.Bolt
              TunnelConnectionState.IDLE -> Icons.Rounded.Lock
            },
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(20.dp),
          )
          Text(
            text = headline,
            style = MaterialTheme.typography.headlineMedium,
            color = accentColor,
            modifier = Modifier.testTag("tunnel_status_text"),
          )
        }
      }

      Text(
        text = when (telemetry.state) {
          TunnelConnectionState.CONNECTED -> stringResource(R.string.home_verified_note)
          TunnelConnectionState.CHECKING_GATEWAY -> {
            if (telemetry.reconnectAttempt > 0) {
              "Roaming reconnect attempt #${telemetry.reconnectAttempt}…"
            } else {
              "Step 1/3: Resolving home gateway endpoint…"
            }
          }
          TunnelConnectionState.HANDSHAKING -> "Step 2/3: Waiting for WireGuard handshake…"
          TunnelConnectionState.VERIFYING_INTERNET -> "Step 3/3: Running HTTPS generate_204 check through tunnel…"
          TunnelConnectionState.ERROR -> "Tunnel torn down before verification passed"
          TunnelConnectionState.IDLE -> stringResource(R.string.home_unverified_note)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = InkSecondary,
      )
    }
  }
}

@Composable
private fun UnpairedHeroCard(onOpenPairing: () -> Unit) {
  TelemetryCard(borderColor = AmberPulse.copy(alpha = 0.5f)) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.Wifi,
        contentDescription = null,
        tint = AmberPulse,
      )
      Text(
        text = stringResource(R.string.home_not_paired_title),
        style = MaterialTheme.typography.titleLarge,
        color = InkPrimary,
      )
    }
    Text(
      text = stringResource(R.string.home_not_paired_body),
      style = MaterialTheme.typography.bodyMedium,
      color = InkSecondary,
    )
    Button(
      onClick = onOpenPairing,
      modifier = Modifier
        .fillMaxWidth()
        .minimumInteractiveComponentSize()
        .testTag("home_open_pairing_button"),
      colors = ButtonDefaults.buttonColors(
        containerColor = SignalCyan,
        contentColor = ObsidianCanvas,
      ),
    ) {
      Text(
        text = stringResource(R.string.home_go_to_pair),
        fontWeight = FontWeight.SemiBold,
      )
      Spacer(modifier = Modifier.width(8.dp))
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
        contentDescription = null,
        modifier = Modifier.size(18.dp),
      )
    }
  }
}

@Composable
private fun MetricTileCard(
  icon: ImageVector,
  iconTint: Color,
  label: String,
  value: String,
  subtitle: String,
  modifier: Modifier = Modifier,
) {
  TelemetryCard(modifier = modifier) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = label,
        tint = iconTint,
        modifier = Modifier.size(18.dp),
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = InkSecondary,
      )
    }
    Text(
      text = value,
      style = TelemetryMonoLarge,
      color = InkPrimary,
    )
    Text(
      text = subtitle,
      style = MaterialTheme.typography.labelSmall,
      color = InkMuted,
    )
  }
}
