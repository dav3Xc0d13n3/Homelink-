package com.example

import android.app.Application
import com.example.vpn.HomeLinkVpnService
import com.wireguard.android.backend.GoBackend

class HomeLinkApplication : Application() {
  override fun onCreate() {
    super.onCreate()
    HomeLinkVpnService.ensureNotificationChannel(this)
    GoBackend.setAlwaysOnCallback {
      HomeLinkVpnService.startFromAlwaysOn(applicationContext)
    }
  }
}
