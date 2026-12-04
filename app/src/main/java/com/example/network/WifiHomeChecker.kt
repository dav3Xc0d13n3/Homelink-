package com.example.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class WifiCheckState(
  val isOnWifi: Boolean,
  val ssid: String?,
  val hasSsidPermission: Boolean,
  val transportLabel: String,
)

class WifiHomeChecker(private val context: Context) {

  fun hasLocationPermissionForSsid(): Boolean {
    return ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.ACCESS_FINE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED
  }

  suspend fun inspectNetwork(): WifiCheckState {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val activeNetwork = cm.activeNetwork
    val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
    val hasLocPerm = hasLocationPermissionForSsid()

    if (caps == null) {
      return WifiCheckState(
        isOnWifi = false,
        ssid = null,
        hasSsidPermission = hasLocPerm,
        transportLabel = "No active network",
      )
    }

    val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    if (!isWifi) {
      val transport = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data (Cellular)"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "Active VPN"
        else -> "Non-Wi-Fi Network"
      }
      return WifiCheckState(
        isOnWifi = false,
        ssid = null,
        hasSsidPermission = hasLocPerm,
        transportLabel = transport,
      )
    }

    val ssid = readCurrentSsid(cm, caps, hasLocPerm)
    return WifiCheckState(
      isOnWifi = true,
      ssid = ssid,
      hasSsidPermission = hasLocPerm,
      transportLabel = "Wi-Fi",
    )
  }

  private suspend fun readCurrentSsid(
    cm: ConnectivityManager,
    activeCaps: NetworkCapabilities,
    hasLocPerm: Boolean,
  ): String? {
    if (!hasLocPerm) return null

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val directSsid = cleanSsid((activeCaps.transportInfo as? WifiInfo)?.ssid)
      if (directSsid != null) return directSsid

      val callbackSsid = withTimeoutOrNull(750L) {
        suspendCancellableCoroutine<String?> { cont ->
          lateinit var callback: ConnectivityManager.NetworkCallback
          callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
              if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && cont.isActive) {
                val info = networkCapabilities.transportInfo as? WifiInfo
                runCatching { cm.unregisterNetworkCallback(callback) }
                cont.resume(cleanSsid(info?.ssid))
              }
            }
          }
          runCatching {
            cm.registerDefaultNetworkCallback(callback)
          }.onFailure {
            if (cont.isActive) cont.resume(null)
          }
          cont.invokeOnCancellation {
            runCatching { cm.unregisterNetworkCallback(callback) }
          }
        }
      }
      if (callbackSsid != null) return callbackSsid
    }

    @Suppress("DEPRECATION")
    val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    @Suppress("DEPRECATION")
    return cleanSsid(wifiManager?.connectionInfo?.ssid)
  }

  private fun cleanSsid(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val trimmed = raw.trim().removePrefix("\"").removeSuffix("\"")
    if (trimmed.equals("<unknown ssid>", ignoreCase = true) || trimmed == "0x") {
      return null
    }
    return trimmed
  }
}
