package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.lowdata.KeepalivePreset
import com.example.lowdata.LowDataConnectConfig
import com.example.lowdata.NetworkProfile
import com.example.pairing.Stage2PairingUiState
import com.example.ui.components.LowDataConnectSettingsSection
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryCard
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
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.ObsidianSurfaceVariant
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalCyanDim
import com.example.ui.theme.TelemetryMonoMedium

@Composable
fun SettingsScreen(
  uiState: Stage2PairingUiState,
  lowDataConfig: LowDataConnectConfig,
  onSaveDeviceName: (String) -> Unit,
  onGenerateKeypair: () -> Unit,
  onUnpairDevice: () -> Unit,
  onGoToPairing: () -> Unit,
  onToggleDebugFakeGateway: (Boolean) -> Unit,
  onDismissBanner: () -> Unit,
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
  modifier: Modifier = Modifier,
) {
  val scrollState = rememberScrollState()
  val identity = uiState.deviceIdentity
  var editableName by remember(identity?.deviceName) {
    mutableStateOf(identity?.deviceName.orEmpty())
  }
  var showUnpairDialog by remember { mutableStateOf(false) }

  LaunchedEffect(uiState.statusBannerMessage) {
    if (uiState.statusBannerMessage != null) {
      kotlinx.coroutines.delay(3500L)
      onDismissBanner()
    }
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
          text = stringResource(R.string.settings_title),
          style = MaterialTheme.typography.headlineMedium,
          color = InkPrimary,
        )
        StatusPill(
          text = stringResource(R.string.stage2_badge),
          dotColor = SignalCyan,
          backgroundColor = SignalCyanDim.copy(alpha = 0.55f),
        )
      }

      uiState.statusBannerMessage?.let { banner ->
        TelemetryCard(
          borderColor = ElectricMint.copy(alpha = 0.5f),
          containerColor = ElectricMintDim.copy(alpha = 0.35f),
        ) {
          Text(
            text = banner,
            style = MaterialTheme.typography.bodyMedium,
            color = ElectricMint,
          )
        }
      }

      // Device Identity & Keystore Keys
      TelemetryCard {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.Smartphone,
            contentDescription = null,
            tint = SignalCyan,
          )
          Text(
            text = stringResource(R.string.settings_identity_title),
            style = MaterialTheme.typography.titleMedium,
            color = InkPrimary,
          )
        }

        SettingsMonoTile(
          label = stringResource(R.string.settings_device_id_label),
          value = identity?.deviceId?.takeIf { it.isNotBlank() } ?: "Deleted (unpaired)",
        )

        Text(
          text = stringResource(R.string.settings_device_name_label),
          style = MaterialTheme.typography.labelSmall,
          color = InkMuted,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          OutlinedTextField(
            value = editableName,
            onValueChange = { editableName = it },
            modifier = Modifier
              .weight(1f)
              .testTag("settings_device_name_input"),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = InkPrimary),
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = SignalCyan,
              unfocusedBorderColor = ObsidianOutline,
              focusedContainerColor = ObsidianCanvas,
              unfocusedContainerColor = ObsidianCanvas,
            ),
          )
          Button(
            onClick = { onSaveDeviceName(editableName) },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("settings_save_name_button"),
            colors = ButtonDefaults.buttonColors(
              containerColor = SignalCyan,
              contentColor = ObsidianCanvas,
            ),
          ) {
            Text(stringResource(R.string.settings_save_name_btn), fontWeight = FontWeight.SemiBold)
          }
        }

        SettingsMonoTile(
          label = stringResource(R.string.pair_pubkey_label),
          value = identity?.publicKeyBase64?.takeIf { it.isNotBlank() } ?: "No WireGuard keypair stored",
          valueColor = if (identity?.hasPrivateKey == true) SignalCyan else InkMuted,
        )

        if (identity?.hasPrivateKey == true) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(MaterialTheme.shapes.small)
              .background(ElectricMintDim.copy(alpha = 0.35f))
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
        } else {
          OutlinedButton(
            onClick = onGenerateKeypair,
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .testTag("settings_generate_keypair_button"),
            border = BorderStroke(1.dp, SignalCyan.copy(alpha = 0.6f)),
          ) {
            Icon(
              imageVector = Icons.Rounded.Key,
              contentDescription = null,
              tint = SignalCyan,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.settings_generate_keys_btn), color = SignalCyan)
          }
        }
      }

      // Paired Gateway Card
      val paired = uiState.pairedGateway
      if (paired != null) {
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
                imageVector = Icons.Rounded.Router,
                contentDescription = null,
                tint = SignalCyan,
              )
              Text(
                text = paired.gatewayName,
                style = MaterialTheme.typography.titleMedium,
                color = InkPrimary,
              )
            }
            StatusPill(
              text = stringResource(R.string.pair_paired_badge),
              dotColor = ElectricMint,
              backgroundColor = ElectricMintDim.copy(alpha = 0.6f),
            )
          }

          SettingsMonoTile(label = stringResource(R.string.stage2_gateway_url_label), value = paired.gatewayUrl)
          SettingsMonoTile(label = stringResource(R.string.pair_endpoint_label), value = paired.endpoint)
          SettingsMonoTile(
            label = stringResource(R.string.pair_tunnel_ip_label),
            value = paired.tunnelIp,
            valueColor = SignalCyan,
          )
          SettingsMonoTile(
            label = stringResource(R.string.stage2_dns_label),
            value = paired.dnsServers.joinToString(", ").ifBlank { "None" },
          )
          SettingsMonoTile(label = stringResource(R.string.pair_gateway_key_label), value = paired.gatewayPublicKey)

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
              text = paired.sessionExpiresAtIso,
              style = TelemetryMonoMedium,
              color = InkPrimary,
            )
          }

          OutlinedButton(
            onClick = { showUnpairDialog = true },
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .testTag("settings_unpair_button"),
            border = BorderStroke(1.dp, CrimsonCoral.copy(alpha = 0.7f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = CrimsonCoral),
          ) {
            Icon(
              imageVector = Icons.Rounded.DeleteForever,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.settings_unpair_btn))
          }
        }
      } else {
        TelemetryCard {
          Text(
            text = stringResource(R.string.settings_not_paired_title),
            style = MaterialTheme.typography.titleMedium,
            color = InkPrimary,
          )
          Text(
            text = stringResource(R.string.settings_not_paired_body),
            style = MaterialTheme.typography.bodyMedium,
            color = InkSecondary,
          )
          Button(
            onClick = onGoToPairing,
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .testTag("settings_go_to_pair_button"),
            colors = ButtonDefaults.buttonColors(
              containerColor = SignalCyan,
              contentColor = ObsidianCanvas,
            ),
          ) {
            Text(stringResource(R.string.home_go_to_pair), fontWeight = FontWeight.SemiBold)
          }
        }
      }

      LowDataConnectSettingsSection(
        config = lowDataConfig,
        onLowDataToggle = onLowDataToggle,
        onSelectKeepalivePreset = onSelectKeepalivePreset,
        onCustomKeepaliveChange = onCustomKeepaliveChange,
        onAutoReconnectChange = onAutoReconnectChange,
        onWifiOnlyChange = onWifiOnlyChange,
        onMobileDataAllowedChange = onMobileDataAllowedChange,
        onMaxRetriesChange = onMaxRetriesChange,
        onBackoffCapSecondsChange = onBackoffCapSecondsChange,
        onIdleDisconnectMinutesChange = onIdleDisconnectMinutesChange,
        onPauseScreenOffMinutesChange = onPauseScreenOffMinutesChange,
        onMonthlyWarningMbChange = onMonthlyWarningMbChange,
        onSelectNetworkProfile = onSelectNetworkProfile,
        onCustomProfileLabelChange = onCustomProfileLabelChange,
      )

      // Debug-only Fake Gateway Switch (never visible or active in release builds)
      if (uiState.isDebugBuild) {
        TelemetryCard(borderColor = AmberPulse.copy(alpha = 0.45f)) {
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
                imageVector = Icons.Rounded.BugReport,
                contentDescription = null,
                tint = AmberPulse,
              )
              Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                  text = "DebugFakeGateway (Debug Builds Only)",
                  style = MaterialTheme.typography.titleMedium,
                  color = AmberPulse,
                )
                Text(
                  text = "Routes /pair calls to a local simulated gateway instead of HTTPS LAN. Disabled automatically in release builds.",
                  style = MaterialTheme.typography.bodyMedium,
                  color = InkSecondary,
                )
              }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
              checked = uiState.useDebugFakeGateway,
              onCheckedChange = onToggleDebugFakeGateway,
              modifier = Modifier.testTag("debug_fake_gateway_switch"),
              colors = SwitchDefaults.colors(
                checkedThumbColor = ObsidianCanvas,
                checkedTrackColor = AmberPulse,
                uncheckedThumbColor = InkSecondary,
                uncheckedTrackColor = ObsidianSurfaceBright,
              ),
            )
          }
        }
      }

      Spacer(modifier = Modifier.height(8.dp))
    }
  }

  if (showUnpairDialog) {
    AlertDialog(
      onDismissRequest = { showUnpairDialog = false },
      containerColor = ObsidianSurface,
      title = {
        Text(
          text = stringResource(R.string.settings_unpair_dialog_title),
          color = InkPrimary,
        )
      },
      text = {
        Text(
          text = stringResource(R.string.settings_unpair_dialog_body),
          color = InkSecondary,
        )
      },
      confirmButton = {
        Button(
          onClick = {
            showUnpairDialog = false
            onUnpairDevice()
          },
          colors = ButtonDefaults.buttonColors(
            containerColor = CrimsonCoral,
            contentColor = InkPrimary,
          ),
          modifier = Modifier.testTag("confirm_unpair_button"),
        ) {
          Text(stringResource(R.string.settings_unpair_confirm))
        }
      },
      dismissButton = {
        TextButton(onClick = { showUnpairDialog = false }) {
          Text(stringResource(R.string.settings_cancel), color = InkSecondary)
        }
      },
    )
  }
}

@Composable
private fun SettingsMonoTile(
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
