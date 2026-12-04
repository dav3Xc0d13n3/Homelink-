package com.example.lowdata

import android.content.Context
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

enum class AccountingNetworkKind {
  MOBILE,
  WIFI,
}

enum class AccountingTimeframe(val label: String) {
  SESSION("Session"),
  TODAY("Today"),
  MONTH("This Month"),
}

data class NetworkTrafficBucket(
  val routedDataBytes: Long = 0L,
  val tunnelDataBytes: Long = 0L,
  val encapsulationOverheadBytes: Long = 0L,
) {
  /**
   * Honest estimate of total bytes transferred across the underlying carrier or Wi-Fi link:
   * app payload routed through WireGuard + WireGuard/API tunnel control bytes + per-packet
   * UDP/IP/WireGuard encapsulation headers.
   */
  val estimatedTotalBytes: Long
    get() = routedDataBytes + tunnelDataBytes + encapsulationOverheadBytes

  fun plus(
    deltaRouted: Long,
    deltaTunnelData: Long,
    deltaEncapsulation: Long,
  ): NetworkTrafficBucket {
    return NetworkTrafficBucket(
      routedDataBytes = (routedDataBytes + deltaRouted.coerceAtLeast(0L)).coerceAtLeast(0L),
      tunnelDataBytes = (tunnelDataBytes + deltaTunnelData.coerceAtLeast(0L)).coerceAtLeast(0L),
      encapsulationOverheadBytes = (encapsulationOverheadBytes + deltaEncapsulation.coerceAtLeast(0L)).coerceAtLeast(0L),
    )
  }

  fun toJson(): JSONObject = JSONObject().apply {
    put("routed", routedDataBytes)
    put("tunnel", tunnelDataBytes)
    put("encap", encapsulationOverheadBytes)
  }

  companion object {
    fun fromJson(json: JSONObject?): NetworkTrafficBucket {
      if (json == null) return NetworkTrafficBucket()
      return NetworkTrafficBucket(
        routedDataBytes = json.optLong("routed", 0L).coerceAtLeast(0L),
        tunnelDataBytes = json.optLong("tunnel", 0L).coerceAtLeast(0L),
        encapsulationOverheadBytes = json.optLong("encap", 0L).coerceAtLeast(0L),
      )
    }
  }
}

data class PeriodTrafficSummary(
  val mobile: NetworkTrafficBucket = NetworkTrafficBucket(),
  val wifi: NetworkTrafficBucket = NetworkTrafficBucket(),
) {
  val totalRoutedDataBytes: Long get() = mobile.routedDataBytes + wifi.routedDataBytes
  val totalTunnelDataBytes: Long get() = mobile.tunnelDataBytes + wifi.tunnelDataBytes

  fun addSample(
    networkKind: AccountingNetworkKind,
    deltaRouted: Long,
    deltaTunnelControl: Long,
    deltaEncapsulation: Long,
  ): PeriodTrafficSummary {
    return when (networkKind) {
      AccountingNetworkKind.MOBILE -> copy(
        mobile = mobile.plus(deltaRouted, deltaTunnelControl, deltaEncapsulation),
      )
      AccountingNetworkKind.WIFI -> copy(
        wifi = wifi.plus(deltaRouted, deltaTunnelControl, deltaEncapsulation),
      )
    }
  }

  fun toJson(): JSONObject = JSONObject().apply {
    put("mobile", mobile.toJson())
    put("wifi", wifi.toJson())
  }

  companion object {
    fun fromJson(json: JSONObject?): PeriodTrafficSummary {
      if (json == null) return PeriodTrafficSummary()
      return PeriodTrafficSummary(
        mobile = NetworkTrafficBucket.fromJson(json.optJSONObject("mobile")),
        wifi = NetworkTrafficBucket.fromJson(json.optJSONObject("wifi")),
      )
    }
  }
}

data class DataAccountingSnapshot(
  val dayKey: String = LocalDate.now().toString(),
  val monthKey: String = YearMonth.now().toString(),
  val session: PeriodTrafficSummary = PeriodTrafficSummary(),
  val today: PeriodTrafficSummary = PeriodTrafficSummary(),
  val month: PeriodTrafficSummary = PeriodTrafficSummary(),
)

/**
 * Pure accounting calculations for separating WireGuard tunnel control data,
 * routed app payload data, and per-packet UDP + WireGuard encapsulation overhead.
 */
object TrafficAccountingCalculator {
  const val WIREGUARD_HANDSHAKE_BYTES = 240L // 148B initiation + 92B response
  const val WIREGUARD_KEEPALIVE_PACKET_BYTES = 60L // 20B IPv4 + 8B UDP + 32B empty WG data packet
  const val PER_PACKET_ENCAPSULATION_BYTES = 60L // 20B IP + 8B UDP + 32B WG framing + Poly1305 tag
  const val DEFAULT_TUNNEL_MTU = 1280L

  fun estimatePacketCount(payloadBytes: Long, mtu: Long = DEFAULT_TUNNEL_MTU): Long {
    val clean = payloadBytes.coerceAtLeast(0L)
    if (clean == 0L) return 0L
    val safeMtu = mtu.coerceAtLeast(576L)
    return (clean + safeMtu - 1L) / safeMtu
  }

  fun estimateEncapsulationOverheadBytes(routedDeltaBytes: Long, mtu: Long = DEFAULT_TUNNEL_MTU): Long {
    return estimatePacketCount(routedDeltaBytes, mtu) * PER_PACKET_ENCAPSULATION_BYTES
  }

  fun applyDelta(
    current: DataAccountingSnapshot,
    networkKind: AccountingNetworkKind,
    deltaRoutedBytes: Long,
    deltaTunnelControlBytes: Long,
    todayDate: LocalDate = LocalDate.now(),
    currentMonth: YearMonth = YearMonth.now(),
  ): DataAccountingSnapshot {
    val cleanRouted = deltaRoutedBytes.coerceAtLeast(0L)
    val cleanControl = deltaTunnelControlBytes.coerceAtLeast(0L)
    val encapBytes = estimateEncapsulationOverheadBytes(cleanRouted)

    val dayStr = todayDate.toString()
    val monthStr = currentMonth.toString()

    val baseToday = if (current.dayKey == dayStr) current.today else PeriodTrafficSummary()
    val baseMonth = if (current.monthKey == monthStr) current.month else PeriodTrafficSummary()

    return DataAccountingSnapshot(
      dayKey = dayStr,
      monthKey = monthStr,
      session = current.session.addSample(networkKind, cleanRouted, cleanControl, encapBytes),
      today = baseToday.addSample(networkKind, cleanRouted, cleanControl, encapBytes),
      month = baseMonth.addSample(networkKind, cleanRouted, cleanControl, encapBytes),
    )
  }
}

object DataAccountingStore {
  private const val PREFS_NAME = "homelink_data_accounting"
  private const val KEY_TODAY_DAY = "today_day"
  private const val KEY_TODAY_JSON = "today_json"
  private const val KEY_MONTH_KEY = "month_key"
  private const val KEY_MONTH_JSON = "month_json"
  private const val KEY_LAST_WARNED_TAG = "last_warned_tag"

  private val lock = Any()
  private val _snapshot = MutableStateFlow(DataAccountingSnapshot())
  val snapshot: StateFlow<DataAccountingSnapshot> = _snapshot.asStateFlow()

  @Volatile
  private var loaded = false

  fun load(context: Context): DataAccountingSnapshot = synchronized(lock) {
    val todayKey = LocalDate.now().toString()
    val monthKey = YearMonth.now().toString()
    if (loaded) {
      val rolled = rollIfNeeded(_snapshot.value, todayKey, monthKey)
      if (rolled !== _snapshot.value) {
        _snapshot.value = rolled
        persist(context, rolled)
      }
      return rolled
    }

    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val storedDay = prefs.getString(KEY_TODAY_DAY, null)
    val storedMonth = prefs.getString(KEY_MONTH_KEY, null)

    val todaySummary = if (storedDay == todayKey) {
      runCatching { PeriodTrafficSummary.fromJson(JSONObject(prefs.getString(KEY_TODAY_JSON, "{}") ?: "{}")) }
        .getOrDefault(PeriodTrafficSummary())
    } else {
      PeriodTrafficSummary()
    }

    val monthSummary = if (storedMonth == monthKey) {
      runCatching { PeriodTrafficSummary.fromJson(JSONObject(prefs.getString(KEY_MONTH_JSON, "{}") ?: "{}")) }
        .getOrDefault(PeriodTrafficSummary())
    } else {
      PeriodTrafficSummary()
    }

    val initial = DataAccountingSnapshot(
      dayKey = todayKey,
      monthKey = monthKey,
      session = PeriodTrafficSummary(),
      today = todaySummary,
      month = monthSummary,
    )
    _snapshot.value = initial
    loaded = true
    initial
  }

  fun startNewSession(context: Context) = synchronized(lock) {
    val base = load(context)
    val reset = base.copy(session = PeriodTrafficSummary())
    _snapshot.value = reset
  }

  fun recordTrafficDelta(
    context: Context,
    networkKind: AccountingNetworkKind,
    deltaRoutedBytes: Long,
    deltaTunnelControlBytes: Long,
  ): DataAccountingSnapshot = synchronized(lock) {
    val base = load(context)
    val next = TrafficAccountingCalculator.applyDelta(
      current = base,
      networkKind = networkKind,
      deltaRoutedBytes = deltaRoutedBytes,
      deltaTunnelControlBytes = deltaTunnelControlBytes,
    )
    _snapshot.value = next
    persist(context, next)
    next
  }

  fun recordApiControlCall(
    context: Context,
    networkKind: AccountingNetworkKind,
    estimatedControlBytes: Long,
  ): DataAccountingSnapshot {
    return recordTrafficDelta(
      context = context,
      networkKind = networkKind,
      deltaRoutedBytes = 0L,
      deltaTunnelControlBytes = estimatedControlBytes,
    )
  }

  fun shouldTriggerMonthlyWarning(context: Context, warningThresholdMb: Long): Boolean {
    if (warningThresholdMb <= 0L) return false
    val snap = load(context)
    val thresholdBytes = warningThresholdMb * 1024L * 1024L
    if (snap.month.mobile.estimatedTotalBytes < thresholdBytes) return false

    val tag = "${snap.monthKey}:$warningThresholdMb"
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val previousTag = prefs.getString(KEY_LAST_WARNED_TAG, null)
    if (previousTag == tag) return false

    prefs.edit().putString(KEY_LAST_WARNED_TAG, tag).apply()
    return true
  }

  private fun rollIfNeeded(
    snap: DataAccountingSnapshot,
    todayKey: String,
    monthKey: String,
  ): DataAccountingSnapshot {
    if (snap.dayKey == todayKey && snap.monthKey == monthKey) return snap
    return snap.copy(
      dayKey = todayKey,
      monthKey = monthKey,
      today = if (snap.dayKey == todayKey) snap.today else PeriodTrafficSummary(),
      month = if (snap.monthKey == monthKey) snap.month else PeriodTrafficSummary(),
    )
  }

  private fun persist(context: Context, snap: DataAccountingSnapshot) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putString(KEY_TODAY_DAY, snap.dayKey)
      .putString(KEY_TODAY_JSON, snap.today.toJson().toString())
      .putString(KEY_MONTH_KEY, snap.monthKey)
      .putString(KEY_MONTH_JSON, snap.month.toJson().toString())
      .apply()
  }
}
