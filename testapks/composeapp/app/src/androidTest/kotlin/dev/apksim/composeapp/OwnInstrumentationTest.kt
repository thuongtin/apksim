package dev.apksim.composeapp

import android.Manifest
import android.app.Application
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An app that puts an Instrumentation of its own into ActivityThread, as plugin frameworks and start-up monitors do. It
 * has no instrumentation context, as an app's own on a device has none, and the main thread's messages go on.
 */
@RunWith(AndroidJUnit4::class)
class OwnInstrumentationTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val activityThread = Class.forName("android.app.ActivityThread")
  private val field = activityThread.getDeclaredField("mInstrumentation").apply { isAccessible = true }

  /** Runs [body] with [own] in ActivityThread. */
  private fun with(own: Instrumentation, body: () -> Unit) {
    val thread = activityThread.getMethod("currentActivityThread").invoke(null)
    val before = field.get(thread)
    try {
      field.set(thread, own)
      assertSame(own, field.get(thread))
      body()
    } finally {
      field.set(thread, before)
    }
  }

  @Test
  fun theMainLoopRunsWithTheAppsOwnInstrumentation() {
    val main = Handler(Looper.getMainLooper())
    val ran = mutableListOf<Int>()
    val done = CountDownLatch(1)
    with(Instrumentation()) {
      main.post { ran += 1 }
      main.postDelayed({ ran += 2; done.countDown() }, 50)
      instrumentation.waitForIdleSync()
      assertTrue("the delayed message never ran", done.await(10, TimeUnit.SECONDS))
    }
    instrumentation.runOnMainSync { ran += 3 }
    assertEquals(listOf(1, 2, 3), ran)
  }

  /** The system keeps these, not the Instrumentation: a new one changes none of them. */
  @Test
  fun permissionsAndReceiversOutliveTheFirstInstrumentation() {
    val action = "${app.packageName}.OWN_INSTRUMENTATION"
    val got = mutableListOf<String>()
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) { got += intent.getStringExtra("n")!! }
    }
    app.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
    with(object : Instrumentation() {}) {
      assertEquals(PackageManager.PERMISSION_GRANTED, app.checkSelfPermission(Manifest.permission.INTERNET))
      assertNotNull("no battery", app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
      app.sendBroadcast(Intent(action).setPackage(app.packageName).putExtra("n", "one"))
      instrumentation.waitForIdleSync()
      assertEquals(listOf("one"), got)
      app.unregisterReceiver(receiver)
    }
    app.sendBroadcast(Intent(action).setPackage(app.packageName).putExtra("n", "two"))
    instrumentation.waitForIdleSync()
    assertEquals(listOf("one"), got)
  }
}
