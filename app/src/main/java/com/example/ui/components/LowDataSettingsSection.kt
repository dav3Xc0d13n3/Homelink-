package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DataSaverOn
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.lowdata.KeepalivePreset
import com.example.lowdata.LowDataConnectConfig
import com.example.lowdata.NetworkProfile
import com.example.lowdata.toWireGuardRuntimePlan
import com.example.ui.theme.AmberPulse
import com.example.ui.theme.AmberPulseDim
import com.example.ui.theme.IceBlue
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.ObsidianSurfaceVariant
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalCyanDim
import com.example.ui.theme.TelemetryMonoMedium
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LowDataConnectSettingsSection(
  config: LowDataConnectConfig,
  onLowDataToggle: (Boolean) -> Unit,
  onSelectKeepalivePreset: (KeepalivePreset) -> Unit,
  onCustomKeepaliveChange: (Int) -> Unit,
  onAutoReconnectChange: (Boolean) -> Unit,
  onWifiOnlyChange: (Boolean) -> Unit,
  onMobileDataAllowedChange: (Boolean) -> Unit,
  onMaxRetriesChange: (Int) -> Unit,
  onBackoffCapSecondsChange: (Int) -> Unit,
  onIdleDisconnectMinutesChange: (Int) -> Unit,
  onPauseScreenOffMinutesChange: (Int) -> Unit,
  onMonthlyWarningMbChange: (Long) -> Unit,
  onSelectNetworkProfile: (NetworkProfile) -> Unit,
  onCustomProfileLabelChange: (String) -> Unit,
) {
  val runtimePlan = config.toWireGuardRuntimePlan()

  // Low Data Connect Card
  TelemetryCard(borderColor = SignalCyan.copy(alpha = 0.35f)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        modifier = Modifier.weight(1f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.DataSaverOn,
          contentDescription = null,
          tint = SignalCyan,
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = stringResource(R.string.low_data_section_title),
            style = MaterialTheme.typography.titleMedium,
            color = InkPrimary,
          )
          Text(
            text = "Long keepalives, event-driven reconnect, and zero idle polling",
            style = MaterialTheme.typography.bodyMedium,
            color = InkSecondary,
          )
        }
      }
      Switch(
        checked = config.lowDataEnabled,
        onCheckedChange = onLowDataToggle,
        modifier = Modifier.testTag("low_data_mode_switch"),
        colors = SwitchDefaults.colors(
          checkedThumbColor = ObsidianCanvas,
          checkedTrackColor = SignalCyan,
          uncheckedThumbColor = InkSecondary,
          uncheckedTrackColor = ObsidianSurfaceBright,
        ),
      )
    }

    // Persistent keepalive presets: Off / 25s / 60s / 120s / Custom
    Text(
      text = stringResource(R.string.low_data_keepalive_title),
      style = MaterialTheme.typography.labelLarge,
      color = InkPrimary,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      KeepalivePreset.entries.forEach { preset ->
        val selected = config.keepalivePreset == preset
        FilterChip(
          selected = selected,
          onClick = { onSelectKeepalivePreset(preset) },
          enabled = config.lowDataEnabled,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("keepalive_chip_${preset.name.lowercase()}"),
          label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = SignalCyanDim,
            selectedLabelColor = SignalCyan,
            containerColor = ObsidianSurfaceVariant,
            labelColor = InkSecondary,
          ),
          border = FilterChipDefaults.filterChipBorder(
            enabled = config.lowDataEnabled,
            selected = selected,
            borderColor = ObsidianOutline,
            selectedBorderColor = SignalCyan,
          ),
        )
      }
    }

    if (config.lowDataEnabled && config.keepalivePreset == KeepalivePreset.CUSTOM) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = "Custom keepalive",
          style = MaterialTheme.typography.bodyMedium,
          color = InkSecondary,
        )
        Text(
          text = "${config.customKeepaliveSeconds}s",
          style = TelemetryMonoMedium,
          color = SignalCyan,
        )
      }
      Slider(
        value = config.customKeepaliveSeconds.toFloat(),
        onValueChange = { onCustomKeepaliveChange(it.roundToInt()) },
        valueRange = 15f..600f,
        steps = 18,
        modifier = Modifier.testTag("custom_keepalive_slider"),
        colors = SliderDefaults.colors(
          thumbColor = SignalCyan,
          activeTrackColor = SignalCyan,
          inactiveTrackColor = ObsidianSurfaceBright,
        ),
      )
    }

    if (runtimePlan.showNatExpiryWarning) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .clip(MaterialTheme.shapes.small)
          .background(AmberPulseDim.copy(alpha = 0.35f))
          .border(1.dp, AmberPulse.copy(alpha = 0.45f), MaterialTheme.shapes.small)
          .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
      ) {
        Icon(
          imageVector = Icons.Rounded.WarningAmber,
          contentDescription = null,
          tint = AmberPulse,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = stringResource(R.string.low_data_nat_warning),
          style = MaterialTheme.typography.bodyMedium,
          color = InkPrimary,
        )
      }
    }

    // Reconnect behaviour toggles
    Text(
      text = stringResource(R.string.low_data_reconnect_title),
      style = MaterialTheme.typography.labelLarge,
      color = InkPrimary,
    )

    SettingToggleRow(
      label = "Auto-reconnect on network change",
      subtitle = "Uses Android NetworkCallback events only (no polling loop)",
      checked = config.autoReconnectOnNetworkChange,
      onCheckedChange = onAutoReconnectChange,
      testTag = "low_data_auto_reconnect_switch",
    )
    SettingToggleRow(
      label = "Wi-Fi only",
      subtitle = "Pause tunnel instead of routing over cellular data",
      checked = config.wifiOnly,
      onCheckedChange = onWifiOnlyChange,
      testTag = "low_data_wifi_only_switch",
    )
    SettingToggleRow(
      label = "Mobile data allowed",
      subtitle = "Permit WireGuard tunnel on cellular networks",
      checked = config.mobileDataAllowed && !config.wifiOnly,
      onCheckedChange = onMobileDataAllowedChange,
      testTag = "low_data_mobile_allowed_switch",
    )

    // Max retries & backoff cap
    Text(
      text = "Max reconnect retries (${config.maxReconnectRetries})",
      style = MaterialTheme.typography.labelMedium,
      color = InkSecondary,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      listOf(2, 3, 5, 8, 10).forEach { count ->
        val selected = config.maxReconnectRetries == count
        FilterChip(
          selected = selected,
          onClick = { onMaxRetriesChange(count) },
          modifier = Modifier.minimumInteractiveComponentSize(),
          label = { Text("$count", style = MaterialTheme.typography.labelSmall) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = SignalCyanDim,
            selectedLabelColor = SignalCyan,
            containerColor = ObsidianSurfaceVariant,
            labelColor = InkSecondary,
          ),
        )
      }
    }

    Text(
      text = "Reconnect backoff cap (${config.backoffCapSeconds}s)",
      style = MaterialTheme.typography.labelMedium,
      color = InkSecondary,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      listOf(15, 30, 60, 120).forEach { cap ->
        val selected = config.backoffCapSeconds == cap
        FilterChip(
          selected = selected,
          onClick = { onBackoffCapSecondsChange(cap) },
          modifier = Modifier.minimumInteractiveComponentSize(),
          label = { Text("${cap}s", style = MaterialTheme.typography.labelSmall) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = SignalCyanDim,
            selectedLabelColor = SignalCyan,
            containerColor = ObsidianSurfaceVariant,
            labelColor = InkSecondary,
          ),
        )
      }
    }

    // Optional idle disconnect & screen-off pause
    Text(
      text = "Disconnect when idle",
      style = MaterialTheme.typography.labelMedium,
      color = InkSecondary,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      listOf(0, 5, 10, 15, 30).forEach { mins ->
        val selected = config.idleDisconnectMinutes == mins
        FilterChip(
          selected = selected,
          onClick = { onIdleDisconnectMinutesChange(mins) },
          modifier = Modifier.minimumInteractiveComponentSize(),
          label = { Text(if (mins == 0) "Off" else "${mins}m", style = MaterialTheme.typography.labelSmall) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = SignalCyanDim,
            selectedLabelColor = SignalCyan,
            containerColor = ObsidianSurfaceVariant,
            labelColor = InkSecondary,
          ),
        )
      }
    }

    Text(
      text = "Pause tunnel when screen is off (off by default)",
      style = MaterialTheme.typography.labelMedium,
      color = InkSecondary,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      listOf(0, 1, 5, 10).forEach { mins ->
        val selected = config.pauseOnScreenOffMinutes == mins
        FilterChip(
          selected = selected,
          onClick = { onPauseScreenOffMinutesChange(mins) },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("screen_off_pause_$mins"),
          label = { Text(if (mins == 0) "Off" else "${mins}m", style = MaterialTheme.typography.labelSmall) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = SignalCyanDim,
            selectedLabelColor = SignalCyan,
            containerColor = ObsidianSurfaceVariant,
            labelColor = InkSecondary,
          ),
        )
      }
    }

    // Monthly mobile data warning threshold
    Text(
      text = "Monthly mobile data warning notification",
      style = MaterialTheme.typography.labelMedium,
      color = InkSecondary,
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      listOf(0L to "Off", 250L to "250 MB", 500L to "500 MB", 1024L to "1 GB", 2048L to "2 GB").forEach { (mb, label) ->
        val selected = config.monthlyMobileWarningMb == mb
        FilterChip(
          selected = selected,
          onClick = { onMonthlyWarningMbChange(mb) },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("monthly_warn_${mb}"),
          label = { Text(label, style = MaterialTheme.typography.labelSmall) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = SignalCyanDim,
            selectedLabelColor = SignalCyan,
            containerColor = ObsidianSurfaceVariant,
            labelColor = InkSecondary,
          ),
        )
      }
    }
  }

  // Neutral Network Profile (Authorised-arrangement label + defaults only)
  var editableProfileLabel by remember(config.customProfileLabel) {
    mutableStateOf(config.customProfileLabel)
  }
  TelemetryCard {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.Public,
        contentDescription = null,
        tint = IceBlue,
      )
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = stringResource(R.string.network_profile_title),
          style = MaterialTheme.typography.titleMedium,
          color = InkPrimary,
        )
        Text(
          text = config.networkProfile.description,
          style = MaterialTheme.typography.bodyMedium,
          color = InkSecondary,
        )
      }
    }

    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      NetworkProfile.entries.forEach { profile ->
        val selected = config.networkProfile == profile
        FilterChip(
          selected = selected,
          onClick = { onSelectNetworkProfile(profile) },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("network_profile_${profile.name.lowercase()}"),
          label = { Text(profile.label, style = MaterialTheme.typography.labelSmall) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = SignalCyanDim,
            selectedLabelColor = SignalCyan,
            containerColor = ObsidianSurfaceVariant,
            labelColor = InkSecondary,
          ),
        )
      }
    }

    OutlinedTextField(
      value = editableProfileLabel,
      onValueChange = {
        editableProfileLabel = it
        onCustomProfileLabelChange(it)
      },
      label = { Text("Optional carrier arrangement label") },
      placeholder = { Text("e.g. Employer APN / Zero-rated portal") },
      singleLine = true,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("network_profile_custom_label_input"),
      textStyle = MaterialTheme.typography.bodyMedium.copy(color = InkPrimary),
      colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = SignalCyan,
        unfocusedBorderColor = ObsidianOutline,
        focusedContainerColor = ObsidianCanvas,
        unfocusedContainerColor = ObsidianCanvas,
        focusedLabelColor = SignalCyan,
        unfocusedLabelColor = InkMuted,
      ),
    )

    Text(
      text = stringResource(R.string.network_profile_honesty_note),
      style = MaterialTheme.typography.labelSmall,
      color = InkMuted,
    )
  }
}

@Composable
private fun SettingToggleRow(
  label: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  testTag: String,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Column(
      modifier = Modifier
        .weight(1f)
        .padding(end = 12.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        color = InkPrimary,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.labelSmall,
        color = InkMuted,
      )
    }
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      modifier = Modifier.testTag(testTag),
      colors = SwitchDefaults.colors(
        checkedThumbColor = ObsidianCanvas,
        checkedTrackColor = SignalCyan,
        uncheckedThumbColor = InkSecondary,
        uncheckedTrackColor = ObsidianSurfaceBright,
      ),
    )
  }
}
