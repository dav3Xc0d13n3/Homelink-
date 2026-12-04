package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ui.preview.MockHomeLinkViewModel
import com.example.ui.preview.TunnelPreviewState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `app name matches HomeLink and backup is disabled`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("HomeLink", appName)
    val allowBackup = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
    assertFalse(allowBackup)
  }

  @Test
  fun `mock preview viewmodel never reaches Connected state`() {
    val mockVm = MockHomeLinkViewModel()
    mockVm.toggleTunnelConnection()
    assertEquals(TunnelPreviewState.Disconnected, mockVm.uiState.value.tunnelState)
  }
}
