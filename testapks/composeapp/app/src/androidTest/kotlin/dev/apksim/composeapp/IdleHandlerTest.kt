package dev.apksim.composeapp

import android.os.HandlerThread
import android.os.Looper
import android.os.MessageQueue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An IdleHandler that throws: MessageQueue.next logs "IdleHandler threw exception" and drops that handler, whatever it
 * threw; the handlers after it run, and the looper goes on. The running instance's own loop is checked by
 * scripts/replaced-class-check.sh (IdleActivity).
 */
@RunWith(AndroidJUnit4::class)
class IdleHandlerTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  @Test
  fun oneThatThrowsIsDroppedOnTheMainLooper() = check(Looper.getMainLooper())

  @Test
  fun oneThatThrowsIsDroppedOnAThreadsLooper() {
    val thread = HandlerThread("idle handlers").apply { start() }
    try {
      check(thread.looper)
    } finally {
      thread.quit()
    }
  }

  private fun check(looper: Looper) {
    val calls = java.util.Collections.synchronizedList(ArrayList<String>())
    val stays = MessageQueue.IdleHandler { calls += "stays"; true }
    val throws = listOf(
      MessageQueue.IdleHandler { calls += "exception"; throw IllegalStateException("from an idle handler") },
      MessageQueue.IdleHandler { calls += "error"; throw NoSuchMethodError("from an idle handler") },
      stays,
    )
    try {
      throws.forEach(looper.queue::addIdleHandler)
      idle(looper) { "stays" in calls }
      idle(looper) { calls.count { it == "stays" } > 1 }
      assertEquals(listOf("exception", "error", "stays"), calls.take(3))
      assertEquals(emptyList<String>(), calls.drop(3).filter { it != "stays" })
    } finally {
      throws.forEach(looper.queue::removeIdleHandler)
    }
  }

  /** Gives [looper] a message at a time until [done]: its idle handlers run when nothing is left. */
  private fun idle(looper: Looper, done: () -> Boolean) {
    val end = System.nanoTime() + 5_000_000_000
    while (!done()) {
      check(System.nanoTime() < end) { "the idle handlers did not run" }
      android.os.Handler(looper).post {}
      if (looper == Looper.getMainLooper()) instrumentation.waitForIdleSync()
      Thread.sleep(5)
    }
  }
}
