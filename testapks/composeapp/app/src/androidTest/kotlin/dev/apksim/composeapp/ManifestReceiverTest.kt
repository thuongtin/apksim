package dev.apksim.composeapp

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A receiver of the manifest is made when a broadcast reaches it, and again for the next one. Robolectric makes them all
 * before Application.onCreate, so the app did not launch with [UnmakeableReceiver] in its manifest and every test here
 * failed; they do too if the broadcasts of a launch that a device keeps from the manifest reach it. Passes on an emulator too.
 */
@RunWith(AndroidJUnit4::class)
class ManifestReceiverTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context: Context = instrumentation.targetContext
  private val log = ManifestReceiverLog

  private fun explicit(n: String) = Intent(context, CountedReceiver::class.java).putExtra("n", n)

  private fun byAction(n: String) = Intent("dev.apksim.testapp.COUNTED").setPackage(context.packageName).putExtra("n", n)

  private fun waitUntil(done: () -> Boolean) {
    val deadline = System.currentTimeMillis() + 10_000
    while (!done() && System.currentTimeMillis() < deadline) {
      instrumentation.waitForIdleSync()
      Thread.sleep(10)
    }
  }

  private fun waitFor(vararg got: String) {
    waitUntil { log.got.size >= got.size }
    assertEquals(got.toList(), log.got.toList())
  }

  /** The final result of an ordered broadcast. */
  private fun ordered(intent: Intent): Pair<Int, String?> {
    val result = CopyOnWriteArrayList<Pair<Int, String?>>()
    context.sendOrderedBroadcast(intent, null, object : BroadcastReceiver() {
      override fun onReceive(c: Context, i: Intent) { result.add(resultCode to resultData) }
    }, null, Activity.RESULT_OK, null, null)
    waitUntil { result.isNotEmpty() }
    return result.single()
  }

  @Before fun forget() {
    log.asked.clear()
    log.made.clear()
    log.got.clear()
  }

  @Test fun eachBroadcastMakesItsOwn() {
    context.sendBroadcast(explicit("1"))
    waitFor("1")
    context.sendBroadcast(byAction("2"))
    waitFor("1", "2")
    assertEquals(2, log.made.size)
    assertNotSame(log.made[0], log.made[1])
    assertEquals(List(2) { CountedReceiver::class.java.name }, log.asked.toList())
  }

  @Test fun twoSentTogetherAreBothDelivered() {
    context.sendOrderedBroadcast(explicit("1"), null)
    context.sendOrderedBroadcast(explicit("2"), null)
    waitFor("1", "2")
  }

  @Test fun answersAnOrderedBroadcast() = assertEquals(7 to "now", ordered(explicit("1").putExtra("answer", "now")))

  @Test fun answersAfterGoAsync() = assertEquals(9 to "later", ordered(byAction("1").putExtra("answer", "later")))

  @Test fun abortingStopsTheReceiversAfterIt() {
    val after = CopyOnWriteArrayList<String>()
    val last = object : BroadcastReceiver() {
      override fun onReceive(c: Context, i: Intent) { after += i.getStringExtra("n") ?: "?" }
    }
    val filter = IntentFilter("dev.apksim.testapp.COUNTED").apply { priority = -1 }
    context.registerReceiver(last, filter, Context.RECEIVER_NOT_EXPORTED)
    try {
      context.sendOrderedBroadcast(byAction("1").putExtra("answer", "stop"), null)
      context.sendOrderedBroadcast(byAction("2").putExtra("answer", "now"), null)
      waitUntil { after.isNotEmpty() }
      assertEquals(listOf("2"), after.toList())
    } finally {
      context.unregisterReceiver(last)
    }
  }
}
