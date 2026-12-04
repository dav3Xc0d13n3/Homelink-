package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.diagnostics.DiagnosticsUiState
import com.example.diagnostics.DiagnosticsViewModel
import com.example.lowdata.DataAccountingSnapshot
import com.example.lowdata.LowDataConnectConfig
import com.example.pairing.PairedGatewayConfig
import com.example.pairing.PairingViewModel
import com.example.pairing.Stage2PairingUiState
import com.example.ui.screens.DiagnosticsScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SecurePairingScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.InkMuted
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalCyanDim
import com.example.vpn.TunnelTelemetrySnapshot
import com.example.vpn.TunnelViewModel

const val ROUTE_HOME = "home"
const val ROUTE_PAIR = "pair"
const val ROUTE_DIAGNOSTICS = "diagnostics"
const val ROUTE_SETTINGS = "settings"

private data class HomeLinkDestination(
  val route: String,
  val labelRes: Int,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
  val testTag: String,
)

private val DESTINATIONS = listOf(
  HomeLinkDestination(
    route = ROUTE_HOME,
    labelRes = R.string.nav_home,
    selectedIcon = Icons.Rounded.Home,
    unselectedIcon = Icons.Outlined.Home,
    testTag = "nav_home",
  ),
  HomeLinkDestination(
    route = ROUTE_PAIR,
    labelRes = R.string.nav_pair,
    selectedIcon = Icons.Rounded.QrCode2,
    unselectedIcon = Icons.Outlined.QrCode2,
    testTag = "nav_pair",
  ),
  HomeLinkDestination(
    route = ROUTE_DIAGNOSTICS,
    labelRes = R.string.nav_diagnostics,
    selectedIcon = Icons.Rounded.NetworkCheck,
    unselectedIcon = Icons.Outlined.NetworkCheck,
    testTag = "nav_diagnostics",
  ),
  HomeLinkDestination(
    route = ROUTE_SETTINGS,
    labelRes = R.string.nav_settings,
    selectedIcon = Icons.Rounded.Settings,
    unselectedIcon = Icons.Outlined.Settings,
    testTag = "nav_settings",
  ),
)

@Composable
fun HomeLinkApp(
  tunnelViewModel: TunnelViewModel = viewModel(),
  diagnosticsViewModel: DiagnosticsViewModel = viewModel(),
  pairingViewModel: PairingViewModel = viewModel(),
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current

  val telemetry by tunnelViewModel.telemetry.collectAsStateWithLifecycle()
  val pairedGateway by tunnelViewModel.pairedGateway.collectAsStateWithLifecycle()
  val lowDataConfig by tunnelViewModel.lowDataConfig.collectAsStateWithLifecycle()
  val accountingSnapshot by tunnelViewModel.accountingSnapshot.collectAsStateWithLifecycle()
  val pendingVpnIntent by tunnelViewModel.pendingVpnPermissionIntent.collectAsStateWithLifecycle()

  val diagnosticsUiState by diagnosticsViewModel.uiState.collectAsStateWithLifecycle()
  val pairingUiState by pairingViewModel.uiState.collectAsStateWithLifecycle()

  val navController = rememberNavController()
  val backStackEntry by navController.currentBackStackEntryAsState()
  val currentRoute = backStackEntry?.destination?.route ?: ROUTE_HOME

  // Skip latency pings unless Home or Diagnostics screen is actively visible in foreground
  DisposableEffect(lifecycleOwner, currentRoute) {
    fun syncVisibility() {
      val resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
      val onTelemetryTab = currentRoute == ROUTE_HOME || currentRoute == ROUTE_DIAGNOSTICS
      tunnelViewModel.setTelemetryScreenVisible(resumed && onTelemetryTab)
    }

    syncVisibility()
    val observer = LifecycleEventObserver { _, _ -> syncVisibility() }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      tunnelViewModel.setTelemetryScreenVisible(false)
    }
  }

  val vpnPermLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
  ) { result ->
    tunnelViewModel.onVpnPermissionResult(result.resultCode == Activity.RESULT_OK)
  }

  val notifPermLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission(),
  ) {
    tunnelViewModel.toggleTunnel()
  }

  LaunchedEffect(pendingVpnIntent) {
    val intent = pendingVpnIntent
    if (intent != null) {
      tunnelViewModel.onVpnPermissionLauncherConsumed()
      vpnPermLauncher.launch(intent)
    }
  }

  LaunchedEffect(pairingUiState.pairedGateway) {
    tunnelViewModel.refreshStatus()
  }

  val handleToggleConnection = {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    } else {
      tunnelViewModel.toggleTunnel()
    }
  }

  val navigateTo = { route: String ->
    navController.navigate(route) {
      popUpTo(navController.graph.findStartDestination().id) {
        saveState = true
      }
      launchSingleTop = true
      restoreState = true
    }
  }

  BoxWithConstraints(
    modifier = Modifier
      .fillMaxSize()
      .background(
        Brush.verticalGradient(
          colors = listOf(
            ObsidianCanvas,
            ObsidianSurface,
            ObsidianCanvas,
          ),
        ),
      ),
  ) {
    val useNavigationRail = maxWidth >= 600.dp

    if (useNavigationRail) {
      Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing,
      ) { innerPadding ->
        Row(
          modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding),
        ) {
          NavigationRail(
            modifier = Modifier
              .fillMaxHeight()
              .border(1.dp, ObsidianOutline),
            containerColor = ObsidianSurface,
          ) {
            DESTINATIONS.forEach { dest ->
              val selected = currentRoute == dest.route
              val label = stringResource(dest.labelRes)
              NavigationRailItem(
                selected = selected,
                onClick = { navigateTo(dest.route) },
                modifier = Modifier.testTag(dest.testTag),
                icon = {
                  Icon(
                    imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                    contentDescription = label,
                  )
                },
                label = { Text(label) },
                colors = NavigationRailItemDefaults.colors(
                  selectedIconColor = SignalCyan,
                  selectedTextColor = SignalCyan,
                  indicatorColor = SignalCyanDim,
                  unselectedIconColor = InkMuted,
                  unselectedTextColor = InkMuted,
                ),
              )
            }
          }

          Column(modifier = Modifier.weight(1f)) {
            HomeLinkNavHost(
              navController = navController,
              telemetry = telemetry,
              pairedGateway = pairedGateway,
              lowDataConfig = lowDataConfig,
              accountingSnapshot = accountingSnapshot,
              onToggleConnection = handleToggleConnection,
              tunnelViewModel = tunnelViewModel,
              diagnosticsUiState = diagnosticsUiState,
              diagnosticsViewModel = diagnosticsViewModel,
              pairingUiState = pairingUiState,
              pairingViewModel = pairingViewModel,
              onNavigateTo = navigateTo,
            )
          }
        }
      }
    } else {
      Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
          NavigationBar(
            containerColor = ObsidianSurface,
            tonalElevation = 0.dp,
          ) {
            DESTINATIONS.forEach { dest ->
              val selected = currentRoute == dest.route
              val label = stringResource(dest.labelRes)
              NavigationBarItem(
                selected = selected,
                onClick = { navigateTo(dest.route) },
                modifier = Modifier.testTag(dest.testTag),
                icon = {
                  Icon(
                    imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                    contentDescription = label,
                  )
                },
                label = { Text(label) },
                colors = NavigationBarItemDefaults.colors(
                  selectedIconColor = SignalCyan,
                  selectedTextColor = SignalCyan,
                  indicatorColor = SignalCyanDim,
                  unselectedIconColor = InkMuted,
                  unselectedTextColor = InkMuted,
                ),
              )
            }
          }
        },
      ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
          HomeLinkNavHost(
            navController = navController,
            telemetry = telemetry,
            pairedGateway = pairedGateway,
            lowDataConfig = lowDataConfig,
            accountingSnapshot = accountingSnapshot,
            onToggleConnection = handleToggleConnection,
            tunnelViewModel = tunnelViewModel,
            diagnosticsUiState = diagnosticsUiState,
            diagnosticsViewModel = diagnosticsViewModel,
            pairingUiState = pairingUiState,
            pairingViewModel = pairingViewModel,
            onNavigateTo = navigateTo,
          )
        }
      }
    }
  }
}

@Composable
private fun HomeLinkNavHost(
  navController: NavHostController,
  telemetry: TunnelTelemetrySnapshot,
  pairedGateway: PairedGatewayConfig?,
  lowDataConfig: LowDataConnectConfig,
  accountingSnapshot: DataAccountingSnapshot,
  onToggleConnection: () -> Unit,
  tunnelViewModel: TunnelViewModel,
  diagnosticsUiState: DiagnosticsUiState,
  diagnosticsViewModel: DiagnosticsViewModel,
  pairingUiState: Stage2PairingUiState,
  pairingViewModel: PairingViewModel,
  onNavigateTo: (String) -> Unit,
) {
  NavHost(
    navController = navController,
    startDestination = ROUTE_HOME,
  ) {
    composable(ROUTE_HOME) {
      HomeScreen(
        telemetry = telemetry,
        pairedGateway = pairedGateway,
        lowDataConfig = lowDataConfig,
        accounting = accountingSnapshot,
        onToggleConnection = onToggleConnection,
        onOpenPairing = { onNavigateTo(ROUTE_PAIR) },
        onOpenDiagnostics = { onNavigateTo(ROUTE_DIAGNOSTICS) },
      )
    }
    composable(ROUTE_PAIR) {
      SecurePairingScreen(
        uiState = pairingUiState,
        onRefreshWifi = pairingViewModel::refreshWifiCheck,
        onProceedFromWifi = pairingViewModel::proceedFromWifiStep,
        onSelectCaptureMode = pairingViewModel::setCaptureMode,
        onQrScanned = pairingViewModel::onQrCodeScanned,
        onGatewayUrlChange = pairingViewModel::updateManualGatewayUrl,
        onCodeChange = pairingViewModel::updateManualCode,
        onFingerprintChange = pairingViewModel::updateManualFingerprint,
        onSubmitManualPair = pairingViewModel::submitManualPairing,
        onBackToStep1 = pairingViewModel::backToStep1,
        onStartFreshPairing = pairingViewModel::startFreshPairing,
        onOpenSettings = { onNavigateTo(ROUTE_SETTINGS) },
      )
    }
    composable(ROUTE_DIAGNOSTICS) {
      DiagnosticsScreen(
        uiState = diagnosticsUiState,
        onRunChecks = diagnosticsViewModel::runChecks,
        onCopyReport = diagnosticsViewModel::copyDiagnosticReport,
        onKeepaliveChange = diagnosticsViewModel::setKeepaliveSeconds,
        onReconnectOnNetworkChangeOnly = diagnosticsViewModel::setReconnectOnNetworkChangeOnly,
      )
    }
    composable(ROUTE_SETTINGS) {
      SettingsScreen(
        uiState = pairingUiState,
        lowDataConfig = lowDataConfig,
        onSaveDeviceName = pairingViewModel::updateDeviceName,
        onGenerateKeypair = pairingViewModel::regenerateKeypair,
        onUnpairDevice = {
          tunnelViewModel.forceDisconnect()
          pairingViewModel.unpairDevice()
        },
        onGoToPairing = { onNavigateTo(ROUTE_PAIR) },
        onToggleDebugFakeGateway = pairingViewModel::setDebugFakeGatewayEnabled,
        onDismissBanner = pairingViewModel::clearStatusBanner,
        onLowDataToggle = tunnelViewModel::setLowDataEnabled,
        onSelectKeepalivePreset = tunnelViewModel::selectKeepalivePreset,
        onCustomKeepaliveChange = tunnelViewModel::setCustomKeepaliveSeconds,
        onAutoReconnectChange = tunnelViewModel::setAutoReconnectOnNetworkChange,
        onWifiOnlyChange = tunnelViewModel::setWifiOnly,
        onMobileDataAllowedChange = tunnelViewModel::setMobileDataAllowed,
        onMaxRetriesChange = tunnelViewModel::setMaxReconnectRetries,
        onBackoffCapSecondsChange = tunnelViewModel::setBackoffCapSeconds,
        onIdleDisconnectMinutesChange = tunnelViewModel::setIdleDisconnectMinutes,
        onPauseScreenOffMinutesChange = tunnelViewModel::setPauseOnScreenOffMinutes,
        onMonthlyWarningMbChange = tunnelViewModel::setMonthlyMobileWarningMb,
        onSelectNetworkProfile = tunnelViewModel::selectNetworkProfile,
        onCustomProfileLabelChange = tunnelViewModel::setCustomProfileLabel,
      )
    }
  }
}
