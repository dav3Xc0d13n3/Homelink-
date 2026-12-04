package com.example.lowdata

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

enum class KeepalivePreset(val label: String, val seconds: Int?) {
  OFF("Off", 0),
  SEC_25("25s", 25),
  SEC_60("60s", 60),
  SEC_120("120s", 120),
  CUSTOM("Custom", null),
}

enum class NetworkProfile(
  val label: String,
  val description: String,
  val defaultKeepalivePreset: KeepalivePreset,
  val defaultKeepaliveSeconds: Int,
  val defaultWifiOnly: Boolean,
  val defaultMobileDataAllowed: Boolean,
) {
  STANDARD(
    label = "Standard Plan / Wi-Fi",
    description = "Normal carrier mobile plan or home Wi-Fi; standard metered data rates apply.",
    defaultKeepalivePreset = KeepalivePreset.SEC_120,
    defaultKeepaliveSeconds = 120,
    defaultWifiOnly = false,
    defaultMobileDataAllowed = true,
  ),
  ZERO_RATED(
    label = "Zero-Rated Service",
    description = "User-labeled carrier zero-rated or sponsored service arrangement (display & keepalive defaults only).",
    defaultKeepalivePreset = KeepalivePreset.CUSTOM,
    defaultKeepaliveSeconds = 180,
    defaultWifiOnly = false,
    defaultMobileDataAllowed = true,
  ),
  EMPLOYER_APN(
    label = "Employer / Enterprise APN",
    description = "User-labeled institutional or employer APN arrangement with shorter NAT timeouts.",
    defaultKeepalivePreset = KeepalivePreset.SEC_60,
    defaultKeepaliveSeconds = 60,
    defaultWifiOnly = false,
    defaultMobileDataAllowed = true,
  ),
  WIFI_ONLY_SAVER(
    label = "Wi-Fi Only Saver",
    description = "Restrict WireGuard routing to Wi-Fi networks and pause when switching to cellular.",
    defaultKeepalivePreset = KeepalivePreset.SEC_120,
    defaultKeepaliveSeconds = 120,
    defaultWifiOnly = true,
    defaultMobileDataAllowed = false,
  ),
}

data class LowDataConnectConfig(
  val lowDataEnabled: Boolean = true,
  val keepalivePreset: KeepalivePreset = KeepalivePreset.SEC_120,
  val customKeepaliveSeconds: Int = 180,
  val autoReconnectOnNetworkChange: Boolean = true,
  val wifiOnly: Boolean = false,
  val mobileDataAllowed: Boolean = true,
  val maxReconnectRetries: Int = 5,
  val backoffCapSeconds: Int = 30,
  val idleDisconnectMinutes: Int = 0, // 0 = disabled
  val pauseOnScreenOffMinutes: Int = 0, // 0 = disabled by default
  val monthlyMobileWarningMb: Long = 0L, // 0 = disabled
  val networkProfile: NetworkProfile = NetworkProfile.STANDARD,
  val customProfileLabel: String = "",
) {
  fun displayProfileLabel(): String {
    val custom = customProfileLabel.trim()
    return if (custom.isNotEmpty()) "${networkProfile.label} ($custom)" else networkProfile.label
  }
}

/**
 * Pure runtime plan derived from [LowDataConnectConfig] for WireGuard config building and
 * [com.example.vpn.HomeLinkVpnService] connection management.
 */
data class WireGuardLowDataPlan(
  val effectiveKeepaliveSeconds: Int,
  val autoReconnectOnNetworkChange: Boolean,
  val allowMobileTransport: Boolean,
  val wifiOnly: Boolean,
  val maxReconnectRetries: Int,
  val backoffCapMs: Long,
  val idleDisconnectMillis: Long?,
  val pauseOnScreenOffMillis: Long?,
  val shouldPollWhenIdle: Boolean,
  val verifyInternetOncePerConnect: Boolean,
  val showNatExpiryWarning: Boolean,
  val monthlyMobileWarningBytes: Long?,
)

fun LowDataConnectConfig.toWireGuardRuntimePlan(): WireGuardLowDataPlan {
  val rawKeepalive = if (!lowDataEnabled) {
    25
  } else {
    when (keepalivePreset) {
      KeepalivePreset.OFF -> 0
      KeepalivePreset.SEC_25 -> 25
      KeepalivePreset.SEC_60 -> 60
      KeepalivePreset.SEC_120 -> 120
      KeepalivePreset.CUSTOM -> customKeepaliveSeconds.coerceIn(10, 600)
    }
  }

  val mobileAllowed = !wifiOnly && mobileDataAllowed
  val clampedRetries = maxReconnectRetries.coerceIn(1, 20)
  val clampedBackoffMs = backoffCapSeconds.coerceIn(5, 300) * 1000L
  val idleMs = idleDisconnectMinutes.takeIf { it > 0 }?.let { it * 60_000L }
  val screenOffMs = pauseOnScreenOffMinutes.takeIf { it > 0 }?.let { it * 60_000L }
  val warningBytes = monthlyMobileWarningMb.takeIf { it > 0L }?.let { it * 1024L * 1024L }

  return WireGuardLowDataPlan(
    effectiveKeepaliveSeconds = rawKeepalive,
    autoReconnectOnNetworkChange = autoReconnectOnNetworkChange,
    allowMobileTransport = mobileAllowed,
    wifiOnly = wifiOnly,
    maxReconnectRetries = clampedRetries,
    backoffCapMs = clampedBackoffMs,
    idleDisconnectMillis = idleMs,
    pauseOnScreenOffMillis = screenOffMs,
    shouldPollWhenIdle = false, // Low Data & default architecture never polls when idle
    verifyInternetOncePerConnect = true,
    showNatExpiryWarning = rawKeepalive == 0 || rawKeepalive >= 90,
    monthlyMobileWarningBytes = warningBytes,
  )
}

object LowDataSettingsStore {
  private const val PREFS_NAME = "homelink_low_data_prefs"
  private const val KEY_CONFIG_JSON = "config_json"

  private val _config = MutableStateFlow(LowDataConnectConfig())
  val config: StateFlow<LowDataConnectConfig> = _config.asStateFlow()

  @Volatile
  private var loaded = false

  fun load(context: Context): LowDataConnectConfig {
    if (loaded) return _config.value
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val raw = prefs.getString(KEY_CONFIG_JSON, null)
    val parsed = if (raw.isNullOrBlank()) LowDataConnectConfig() else decodeJson(raw)
    _config.value = parsed
    loaded = true
    return parsed
  }

  fun update(context: Context, transform: (LowDataConnectConfig) -> LowDataConnectConfig): LowDataConnectConfig {
    if (!loaded) load(context)
    var updated = _config.value
    _config.update { current ->
      updated = transform(current)
      updated
    }
    persist(context, updated)
    return updated
  }

  fun applyNetworkProfile(context: Context, profile: NetworkProfile): LowDataConnectConfig {
    return update(context) { current ->
      current.copy(
        networkProfile = profile,
        keepalivePreset = profile.defaultKeepalivePreset,
        customKeepaliveSeconds = profile.defaultKeepaliveSeconds,
        wifiOnly = profile.defaultWifiOnly,
        mobileDataAllowed = profile.defaultMobileDataAllowed,
      )
    }
  }

  private fun persist(context: Context, config: LowDataConnectConfig) {
    val json = JSONObject().apply {
      put("low_data_enabled", config.lowDataEnabled)
      put("keepalive_preset", config.keepalivePreset.name)
      put("custom_keepalive_seconds", config.customKeepaliveSeconds)
      put("auto_reconnect", config.autoReconnectOnNetworkChange)
      put("wifi_only", config.wifiOnly)
      put("mobile_allowed", config.mobileDataAllowed)
      put("max_retries", config.maxReconnectRetries)
      put("backoff_cap_seconds", config.backoffCapSeconds)
      put("idle_disconnect_minutes", config.idleDisconnectMinutes)
      put("pause_screen_off_minutes", config.pauseOnScreenOffMinutes)
      put("monthly_mobile_warning_mb", config.monthlyMobileWarningMb)
      put("network_profile", config.networkProfile.name)
      put("custom_profile_label", config.customProfileLabel)
    }
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putString(KEY_CONFIG_JSON, json.toString())
      .apply()
  }

  private fun decodeJson(raw: String): LowDataConnectConfig {
    return runCatching {
      val json = JSONObject(raw)
      val preset = runCatching {
        KeepalivePreset.valueOf(json.optString("keepalive_preset", KeepalivePreset.SEC_120.name))
      }.getOrDefault(KeepalivePreset.SEC_120)
      val profile = runCatching {
        NetworkProfile.valueOf(json.optString("network_profile", NetworkProfile.STANDARD.name))
      }.getOrDefault(NetworkProfile.STANDARD)

      LowDataConnectConfig(
        lowDataEnabled = json.optBoolean("low_data_enabled", true),
        keepalivePreset = preset,
        customKeepaliveSeconds = json.optInt("custom_keepalive_seconds", 180).coerceIn(10, 600),
        autoReconnectOnNetworkChange = json.optBoolean("auto_reconnect", true),
        wifiOnly = json.optBoolean("wifi_only", false),
        mobileDataAllowed = json.optBoolean("mobile_allowed", true),
        maxReconnectRetries = json.optInt("max_retries", 5).coerceIn(1, 20),
        backoffCapSeconds = json.optInt("backoff_cap_seconds", 30).coerceIn(5, 300),
        idleDisconnectMinutes = json.optInt("idle_disconnect_minutes", 0).coerceAtLeast(0),
        pauseOnScreenOffMinutes = json.optInt("pause_screen_off_minutes", 0).coerceAtLeast(0),
        monthlyMobileWarningMb = json.optLong("monthly_mobile_warning_mb", 0L).coerceAtLeast(0L),
        networkProfile = profile,
        customProfileLabel = json.optString("custom_profile_label", "").take(48),
      )
    }.getOrDefault(LowDataConnectConfig())
  }
}
