package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DataSaverOn
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.diagnostics.DiagnosticCheckId
import com.example.diagnostics.DiagnosticCheckItem
import com.example.diagnostics.DiagnosticRowStatus
import com.example.diagnostics.DiagnosticsUiState
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryCard
import com.example.ui.preview.formatBytes
import com.example.ui.theme.AmberPulse
import com.example.ui.theme.CrimsonCoral
import com.example.ui.theme.CrimsonCoralDim
import com.example.ui.theme.ElectricMint
import com.example.ui.theme.IceBlue
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.ObsidianSurfaceVariant
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.TelemetryMonoLarge
import com.example.ui.theme.TelemetryMonoMedium
import kotlin.math.roundToInt

@Composable
fun DiagnosticsScreen(
  uiState: DiagnosticsUiState,
  onRunChecks: () -> Unit,
  onCopyReport: () -> Unit,
  onKeepaliveChange: (Int) -> Unit,
  onReconnectOnNetworkChangeOnly: (Boolean) -> Unit,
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
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
          text = stringResource(R.string.diag_title),
          style = MaterialTheme.typography.headlineMedium,
          color = InkPrimary,
        )
        Text(
          text = stringResource(R.string.diag_subtitle),
          style = MaterialTheme.typography.bodyMedium,
          color = InkSecondary,
        )
      }

      // Runner Controls: Run checks + Copy diagnostic report
      TelemetryCard(borderColor = SignalCyan.copy(alpha = 0.35f)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Button(
            onClick = onRunChecks,
            enabled = !uiState.isRunning,
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .testTag("run_diagnostics_checks_button"),
            colors = ButtonDefaults.buttonColors(
              containerColor = SignalCyan,
              contentColor = ObsidianCanvas,
              disabledContainerColor = SignalCyan.copy(alpha = 0.45f),
              disabledContentColor = ObsidianCanvas,
            ),
          ) {
            if (uiState.isRunning) {
              CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = ObsidianCanvas,
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = stringResource(R.string.diag_running_checks_btn),
                fontWeight = FontWeight.SemiBold,
              )
            } else {
              Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = stringResource(R.string.diag_run_checks_btn),
                fontWeight = FontWeight.SemiBold,
              )
            }
          }

          OutlinedButton(
            onClick = onCopyReport,
            modifier = Modifier
              .weight(1f)
              .minimumInteractiveComponentSize()
              .testTag("copy_diagnostic_report_button"),
            border = BorderStroke(1.dp, ObsidianOutline),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = InkPrimary),
          ) {
            Icon(
              imageVector = Icons.Rounded.ContentCopy,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
              tint = SignalCyan,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = stringResource(R.string.diag_copy_report_btn),
              maxLines = 1,
            )
          }
        }

        AnimatedVisibility(visible = uiState.reportCopied) {
          StatusPill(
            text = stringResource(R.string.diag_report_copied_label),
            dotColor = ElectricMint,
            backgroundColor = ObsidianSurfaceVariant,
            modifier = Modifier.testTag("diagnostic_report_copied_pill"),
          )
        }
      }

      // Unified Error Callout Card (when Connect or Diagnostics fails)
      uiState.activeError?.let { err ->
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
              contentDescription = err.title,
              tint = CrimsonCoral,
            )
            Text(
              text = err.title,
              style = MaterialTheme.typography.titleLarge,
              color = CrimsonCoral,
              modifier = Modifier.testTag("diagnostic_error_title"),
            )
          }
          Text(
            text = "${stringResource(R.string.error_likely_cause_label)}: ${err.likelyCause}",
            style = MaterialTheme.typography.bodyMedium,
            color = InkPrimary,
          )
          if (!uiState.activeErrorDetail.isNullOrBlank()) {
            Text(
              text = uiState.activeErrorDetail,
              style = MaterialTheme.typography.labelMedium,
              color = CrimsonCoral,
            )
          }
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .clip(MaterialTheme.shapes.small)
              .background(ObsidianCanvas.copy(alpha = 0.72f))
              .padding(12.dp),
          ) {
            Text(
              text = "${stringResource(R.string.error_suggested_fix_label)}: ${err.suggestedFix}",
              style = MaterialTheme.typography.bodyMedium,
              color = InkSecondary,
            )
          }
        }
      }

      // 8 Real Diagnostic Checks
      TelemetryCard {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.diag_pipeline_title),
            style = MaterialTheme.typography.titleMedium,
            color = InkPrimary,
          )
          uiState.lastRunTimestampIso?.let {
            Text(
              text = "Last run ${it.substringAfter('T').take(8)}Z",
              style = MaterialTheme.typography.labelSmall,
              color = InkMuted,
            )
          }
        }

        uiState.checks.forEach { item ->
          DiagnosticCheckRow(
            item = item,
            latencyHistoryMs = if (item.id == DiagnosticCheckId.CONNECTION_LATENCY) {
              uiState.latencyHistoryMs
            } else {
              emptyList()
            },
          )
        }
      }

      // Summary Telemetry Row
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        DiagMetricBox(
          modifier = Modifier.weight(1f),
          label = stringResource(R.string.diag_metric_latency),
          value = uiState.lastLatencyMs?.let { "$it ms" } ?: "--",
          valueColor = if (uiState.lastLatencyMs != null) ElectricMint else InkMuted,
        )
        DiagMetricBox(
          modifier = Modifier.weight(1.3f),
          label = stringResource(R.string.diag_metric_routing),
          value = if (uiState.routingModeLabel.startsWith("Full")) "Full Tunnel" else "Disconnected",
          valueColor = IceBlue,
        )
        DiagMetricBox(
          modifier = Modifier.weight(1f),
          label = stringResource(R.string.diag_metric_keepalive),
          value = "${uiState.keepaliveSeconds}s",
          valueColor = SignalCyan,
        )
      }

      // Mobile Data Split Breakdown Card (Routed vs Overhead)
      TelemetryCard {
        Text(
          text = "Mobile Data Breakdown",
          style = MaterialTheme.typography.titleMedium,
          color = InkPrimary,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          DiagMetricBox(
            modifier = Modifier.weight(1f),
            label = "Routed Traffic",
            value = formatBytes(uiState.routedTrafficBytes),
            valueColor = ElectricMint,
          )
          DiagMetricBox(
            modifier = Modifier.weight(1f),
            label = "Tunnel Overhead",
            value = formatBytes(uiState.tunnelOverheadBytes),
            valueColor = AmberPulse,
          )
        }
      }

      // Low-Data Mode Engineering Controls
      TelemetryCard {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.DataSaverOn,
            contentDescription = null,
            tint = SignalCyan,
          )
          Text(
            text = stringResource(R.string.diag_low_data_settings_title),
            style = MaterialTheme.typography.titleMedium,
            color = InkPrimary,
          )
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = stringResource(R.string.diag_keepalive_slider_label),
              style = MaterialTheme.typography.bodyMedium,
              color = InkSecondary,
            )
            Text(
              text = "${uiState.keepaliveSeconds}s",
              style = TelemetryMonoMedium,
              color = SignalCyan,
            )
          }
          Slider(
            value = uiState.keepaliveSeconds.toFloat(),
            onValueChange = { onKeepaliveChange(it.roundToInt()) },
            valueRange = 25f..300f,
            steps = 10,
            modifier = Modifier.testTag("keepalive_slider"),
            colors = SliderDefaults.colors(
              thumbColor = SignalCyan,
              activeTrackColor = SignalCyan,
              inactiveTrackColor = ObsidianSurfaceBright,
            ),
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = stringResource(R.string.diag_network_only_label),
            style = MaterialTheme.typography.bodyMedium,
            color = InkPrimary,
            modifier = Modifier.weight(1f),
          )
          Switch(
            checked = uiState.reconnectOnNetworkChangeOnly,
            onCheckedChange = onReconnectOnNetworkChangeOnly,
            modifier = Modifier.testTag("reconnect_network_change_switch"),
            colors = SwitchDefaults.colors(
              checkedThumbColor = ObsidianCanvas,
              checkedTrackColor = SignalCyan,
              uncheckedThumbColor = InkSecondary,
              uncheckedTrackColor = ObsidianSurfaceBright,
            ),
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = stringResource(R.string.diag_no_idle_polling_label),
            style = MaterialTheme.typography.bodyMedium,
            color = InkSecondary,
          )
          StatusPill(
            text = stringResource(R.string.diag_disabled_badge),
            dotColor = ElectricMint,
            backgroundColor = ObsidianSurfaceVariant,
          )
        }
      }

      // CGNAT & NAT Traversal Transparency Card
      TelemetryCard {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.Info,
            contentDescription = null,
            tint = IceBlue,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text = stringResource(R.string.diag_cgnat_note_title),
            style = MaterialTheme.typography.titleMedium,
            color = InkPrimary,
          )
        }
        Text(
          text = stringResource(R.string.diag_cgnat_note_body),
          style = MaterialTheme.typography.bodyMedium,
          color = InkSecondary,
        )
      }

      Spacer(modifier = Modifier.height(8.dp))
    }
  }
}

@Composable
private fun DiagnosticCheckRow(
  item: DiagnosticCheckItem,
  latencyHistoryMs: List<Long>,
) {
  val tint = when (item.status) {
    DiagnosticRowStatus.PASS -> ElectricMint
    DiagnosticRowStatus.RUNNING -> AmberPulse
    DiagnosticRowStatus.FAIL -> CrimsonCoral
    DiagnosticRowStatus.SKIPPED,
    DiagnosticRowStatus.NOT_RUN -> InkMuted
  }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clip(MaterialTheme.shapes.small)
      .background(ObsidianSurfaceVariant)
      .padding(horizontal = 12.dp, vertical = 10.dp)
      .testTag("diag_row_${item.id.name.lowercase()}"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Box(
        modifier = Modifier
          .size(30.dp)
          .clip(CircleShape)
          .background(tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
      ) {
        when (item.status) {
          DiagnosticRowStatus.RUNNING -> CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            strokeWidth = 2.dp,
            color = AmberPulse,
          )
          DiagnosticRowStatus.PASS -> Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = "Pass: ${item.label}",
            tint = ElectricMint,
            modifier = Modifier.size(18.dp),
          )
          DiagnosticRowStatus.FAIL -> Icon(
            imageVector = Icons.Rounded.Cancel,
            contentDescription = "Fail: ${item.label}",
            tint = CrimsonCoral,
            modifier = Modifier.size(18.dp),
          )
          DiagnosticRowStatus.SKIPPED,
          DiagnosticRowStatus.NOT_RUN -> Icon(
            imageVector = Icons.Rounded.RadioButtonUnchecked,
            contentDescription = "Not run: ${item.label}",
            tint = InkMuted,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = item.label,
          style = MaterialTheme.typography.labelLarge,
          color = InkPrimary,
        )
        Text(
          text = item.detail,
          style = MaterialTheme.typography.bodyMedium,
          color = when (item.status) {
            DiagnosticRowStatus.FAIL -> CrimsonCoral
            DiagnosticRowStatus.PASS -> InkPrimary.copy(alpha = 0.9f)
            else -> InkSecondary
          },
        )
      }
    }

    if (item.id == DiagnosticCheckId.CONNECTION_LATENCY && latencyHistoryMs.isNotEmpty()) {
      LatencySparkline(
        samples = latencyHistoryMs,
        modifier = Modifier
          .fillMaxWidth()
          .height(38.dp)
          .testTag("latency_sparkline"),
      )
    }
  }
}

@Composable
private fun LatencySparkline(
  samples: List<Long>,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier
      .clip(MaterialTheme.shapes.extraSmall)
      .background(ObsidianCanvas.copy(alpha = 0.65f))
      .padding(horizontal = 10.dp, vertical = 6.dp),
  ) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      if (samples.isEmpty()) return@Canvas
      val maxVal = (samples.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
      val minVal = (samples.minOrNull() ?: 0L).toFloat()
      val span = (maxVal - minVal).coerceAtLeast(1f)

      if (samples.size == 1) {
        val y = size.height * 0.5f
        drawLine(
          color = SignalCyan,
          start = Offset(0f, y),
          end = Offset(size.width, y),
          strokeWidth = 2.dp.toPx(),
          cap = StrokeCap.Round,
        )
        drawCircle(
          color = ElectricMint,
          radius = 3.5.dp.toPx(),
          center = Offset(size.width, y),
        )
        return@Canvas
      }

      val stepX = size.width / (samples.size - 1).coerceAtLeast(1)
      val path = Path()
      val fillPath = Path()

      samples.forEachIndexed { index, value ->
        val x = index * stepX
        val normalized = (value - minVal) / span
        val y = size.height - (normalized * (size.height - 6.dp.toPx()) + 3.dp.toPx())
        if (index == 0) {
          path.moveTo(x, y)
          fillPath.moveTo(x, size.height)
          fillPath.lineTo(x, y)
        } else {
          path.lineTo(x, y)
          fillPath.lineTo(x, y)
        }
        if (index == samples.lastIndex) {
          fillPath.lineTo(x, size.height)
          fillPath.close()
        }
      }

      drawPath(
        path = fillPath,
        brush = Brush.verticalGradient(
          colors = listOf(
            SignalCyan.copy(alpha = 0.28f),
            Color.Transparent,
          ),
        ),
      )
      drawPath(
        path = path,
        color = SignalCyan,
        style = Stroke(
          width = 2.dp.toPx(),
          cap = StrokeCap.Round,
          join = StrokeJoin.Round,
        ),
      )

      val lastNormalized = (samples.last() - minVal) / span
      val lastY = size.height - (lastNormalized * (size.height - 6.dp.toPx()) + 3.dp.toPx())
      drawCircle(
        color = ElectricMint,
        radius = 3.5.dp.toPx(),
        center = Offset(size.width, lastY),
      )
    }
  }
}

@Composable
private fun DiagMetricBox(
  label: String,
  value: String,
  valueColor: Color,
  modifier: Modifier = Modifier,
) {
  TelemetryCard(modifier = modifier) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = InkMuted,
    )
    Text(
      text = value,
      style = if (value.length <= 8) TelemetryMonoLarge else TelemetryMonoMedium,
      color = valueColor,
    )
  }
}
