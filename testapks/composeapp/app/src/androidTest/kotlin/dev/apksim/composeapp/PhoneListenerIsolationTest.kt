package dev.apksim.composeapp

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Telephony listener registries live in the runtime's shadow; SimRunner.resetState() must clear them between
 * instrumented tests. Test a deliberately leaves a strongly reachable listener and callback registered; test b
 * triggers airplane mode and checks neither stale registration receives the notification.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class PhoneListenerIsolationTest {
  companion object {
    @Volatile private var notifications = 0
    private var leakedListener: PhoneStateListener? = null
    private var leakedCallback: TelephonyCallback? = null
  }

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext

  private fun granted(permission: String) =
    context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

  private fun ensureGranted(permission: String) {
    if (!granted(permission)) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
    assertTrue(permission, granted(permission))
  }

  private fun ensureRevoked(permission: String) {
    if (granted(permission)) instrumentation.uiAutomation.revokeRuntimePermission(context.packageName, permission)
    assertFalse(permission, granted(permission))
  }

  private fun shell(command: String): String {
    val pfd = instrumentation.uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString().trim() }
  }

  private fun waitFor(what: String, done: () -> Boolean) {
    val deadline = System.currentTimeMillis() + 5_000
    while (!done()) {
      assertTrue("timed out waiting for $what", System.currentTimeMillis() < deadline)
      instrumentation.waitForIdleSync()
      Thread.sleep(10)
    }
  }

  @Test
  fun a_registersListenerAndCallbackWithoutUnregistering() {
    ensureGranted(Manifest.permission.READ_PHONE_STATE)
    try {
      notifications = 0
      val listener = object : PhoneStateListener(context.mainExecutor) {
        override fun onServiceStateChanged(serviceState: ServiceState?) { notifications++ }
      }
      val callback = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
        override fun onServiceStateChanged(serviceState: ServiceState) { notifications++ }
      }
      leakedListener = listener
      leakedCallback = callback
      val tm = context.getSystemService(TelephonyManager::class.java)
      tm.listen(listener, PhoneStateListener.LISTEN_SERVICE_STATE)
      tm.registerTelephonyCallback(context.mainExecutor, callback)
      waitFor("both initial registrations") { notifications == 2 }
      assertEquals("both registrations deliver their initial state", 2, notifications)
    } finally {
      ensureRevoked(Manifest.permission.READ_PHONE_STATE)
    }
  }

  @Test
  fun b_resetClearsStaleListenerAndCallback() {
    assumeTrue("apksim's network command", Build.FINGERPRINT == "robolectric")
    ensureGranted(Manifest.permission.READ_PHONE_STATE)
    try {
      val before = notifications
      shell("apksim network offline")
      instrumentation.waitForIdleSync()
      shell("apksim network online")
      instrumentation.waitForIdleSync()
      Thread.sleep(100)
      assertEquals("stale registrations must not hear the next test's network change", before, notifications)
    } finally {
      shell("apksim network online")
      ensureRevoked(Manifest.permission.READ_PHONE_STATE)
    }
  }
}
