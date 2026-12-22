package dev.apksim.composeapp

import android.app.Instrumentation
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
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

  @Test
  fun theMainLoopRunsWithTheAppsOwnInstrumentation() {
    val activityThread = Class.forName("android.app.ActivityThread")
    val thread = activityThread.getMethod("currentActivityThread").invoke(null)
    val field = activityThread.getDeclaredField("mInstrumentation").apply { isAccessible = true }
    val before = field.get(thread)
    val own = Instrumentation()
    val main = Handler(Looper.getMainLooper())
    val ran = mutableListOf<Int>()
    val done = CountDownLatch(1)
    try {
      field.set(thread, own)
      assertSame(own, field.get(thread))
      main.post { ran += 1 }
      main.postDelayed({ ran += 2; done.countDown() }, 50)
      instrumentation.waitForIdleSync()
      assertTrue("the delayed message never ran", done.await(10, TimeUnit.SECONDS))
    } finally {
      field.set(thread, before)
    }
    instrumentation.runOnMainSync { ran += 3 }
    assertEquals(listOf(1, 2, 3), ran)
  }
}
