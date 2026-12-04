package com.example

import com.example.lowdata.AccountingNetworkKind
import com.example.lowdata.DataAccountingSnapshot
import com.example.lowdata.KeepalivePreset
import com.example.lowdata.LowDataConnectConfig
import com.example.lowdata.NetworkProfile
import com.example.lowdata.TrafficAccountingCalculator
import com.example.lowdata.toWireGuardRuntimePlan
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage6LowDataTest {

  @Test
  fun `accounting separates tunnel data from routed data and adds per-packet encapsulation overhead`() {
    val day1 = LocalDate.of(2026, 12, 1)
    val month1 = YearMonth.of(2026, 12)
    var snap = DataAccountingSnapshot(dayKey = day1.toString(), monthKey = month1.toString())

    // Handshake + API control call on mobile (no routed payload yet)
    snap = TrafficAccountingCalculator.applyDelta(
      current = snap,
      networkKind = AccountingNetworkKind.MOBILE,
      deltaRoutedBytes = 0L,
      deltaTunnelControlBytes = 240L + 560L,
      todayDate = day1,
      currentMonth = month1,
    )
    assertEquals(0L, snap.session.mobile.routedDataBytes)
    assertEquals(800L, snap.session.mobile.tunnelDataBytes)
    assertEquals(0L, snap.session.mobile.encapsulationOverheadBytes)
    assertEquals(800L, snap.session.mobile.estimatedTotalBytes)

    // 2560 bytes routed over mobile (= 2 packets at 1280 MTU -> 2 * 60B = 120B encap)
    snap = TrafficAccountingCalculator.applyDelta(
      current = snap,
      networkKind = AccountingNetworkKind.MOBILE,
      deltaRoutedBytes = 2560L,
      deltaTunnelControlBytes = 60L, // keepalive
      todayDate = day1,
      currentMonth = month1,
    )
    assertEquals(2560L, snap.session.mobile.routedDataBytes)
    assertEquals(860L, snap.session.mobile.tunnelDataBytes)
    assertEquals(120L, snap.session.mobile.encapsulationOverheadBytes)
    assertEquals(2560L + 860L + 120L, snap.session.mobile.estimatedTotalBytes)

    // Wi-Fi traffic stays isolated from mobile bucket
    snap = TrafficAccountingCalculator.applyDelta(
      current = snap,
      networkKind = AccountingNetworkKind.WIFI,
      deltaRoutedBytes = 1280L,
      deltaTunnelControlBytes = 240L,
      todayDate = day1,
      currentMonth = month1,
    )
    assertEquals(2560L, snap.month.mobile.routedDataBytes)
    assertEquals(1280L, snap.month.wifi.routedDataBytes)
    assertEquals(240L, snap.month.wifi.tunnelDataBytes)

    // Next day resets today bucket while keeping month totals
    val day2 = LocalDate.of(2026, 12, 2)
    snap = TrafficAccountingCalculator.applyDelta(
      current = snap,
      networkKind = AccountingNetworkKind.MOBILE,
      deltaRoutedBytes = 100L,
      deltaTunnelControlBytes = 0L,
      todayDate = day2,
      currentMonth = month1,
    )
    assertEquals(100L, snap.today.mobile.routedDataBytes)
    assertEquals(2660L, snap.month.mobile.routedDataBytes)

    // Next month resets both today and month buckets
    val day3 = LocalDate.of(2027, 1, 1)
    val month2 = YearMonth.of(2027, 1)
    snap = TrafficAccountingCalculator.applyDelta(
      current = snap,
      networkKind = AccountingNetworkKind.MOBILE,
      deltaRoutedBytes = 500L,
      deltaTunnelControlBytes = 0L,
      todayDate = day3,
      currentMonth = month2,
    )
    assertEquals(500L, snap.today.mobile.routedDataBytes)
    assertEquals(500L, snap.month.mobile.routedDataBytes)
  }

  @Test
  fun `settings to WireGuard runtime plan maps keepalive presets, NAT warnings, and transport limits`() {
    val offConfig = LowDataConnectConfig(
      lowDataEnabled = true,
      keepalivePreset = KeepalivePreset.OFF,
    ).toWireGuardRuntimePlan()
    assertEquals(0, offConfig.effectiveKeepaliveSeconds)
    assertTrue(offConfig.showNatExpiryWarning)
    assertFalse(offConfig.shouldPollWhenIdle)
    assertTrue(offConfig.verifyInternetOncePerConnect)
    assertNull(offConfig.pauseOnScreenOffMillis)
    assertNull(offConfig.idleDisconnectMillis)

    val standard25 = LowDataConnectConfig(
      lowDataEnabled = true,
      keepalivePreset = KeepalivePreset.SEC_25,
    ).toWireGuardRuntimePlan()
    assertEquals(25, standard25.effectiveKeepaliveSeconds)
    assertFalse(standard25.showNatExpiryWarning)

    val customClamped = LowDataConnectConfig(
      lowDataEnabled = true,
      keepalivePreset = KeepalivePreset.CUSTOM,
      customKeepaliveSeconds = 999,
      wifiOnly = true,
      mobileDataAllowed = true,
      idleDisconnectMinutes = 15,
      pauseOnScreenOffMinutes = 5,
      maxReconnectRetries = 3,
      backoffCapSeconds = 45,
      monthlyMobileWarningMb = 500L,
    ).toWireGuardRuntimePlan()
    assertEquals(600, customClamped.effectiveKeepaliveSeconds)
    assertTrue(customClamped.showNatExpiryWarning)
    assertFalse(customClamped.allowMobileTransport)
    assertTrue(customClamped.wifiOnly)
    assertEquals(15 * 60_000L, customClamped.idleDisconnectMillis)
    assertEquals(5 * 60_000L, customClamped.pauseOnScreenOffMillis)
    assertEquals(3, customClamped.maxReconnectRetries)
    assertEquals(45_000L, customClamped.backoffCapMs)
    assertEquals(500L * 1024L * 1024L, customClamped.monthlyMobileWarningBytes)

    // When Low Data mode is disabled, keepalive falls back to 25s
    val disabledLowData = LowDataConnectConfig(
      lowDataEnabled = false,
      keepalivePreset = KeepalivePreset.SEC_120,
    ).toWireGuardRuntimePlan()
    assertEquals(25, disabledLowData.effectiveKeepaliveSeconds)
  }

  @Test
  fun `network profile label formats neutrally for display`() {
    val profileCfg = LowDataConnectConfig(
      networkProfile = NetworkProfile.ZERO_RATED,
      customProfileLabel = "Campus Zero-Rate",
    )
    assertEquals("Zero-Rated Service (Campus Zero-Rate)", profileCfg.displayProfileLabel())
  }
}
