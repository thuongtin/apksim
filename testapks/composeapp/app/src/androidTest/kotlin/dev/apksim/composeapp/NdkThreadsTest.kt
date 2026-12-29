package dev.apksim.composeapp

import android.graphics.SurfaceTexture
import android.os.ParcelFileDescriptor
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Native threads that called the NDK leave no Java thread once they have ended. */
@RunWith(AndroidJUnit4::class)
class NdkThreadsTest {
  // The fault was a Mac's: apksim on Linux detaches as a device does, and its shim lacks some of these calls.
  @Before fun notOnApksimsLinux() {
    val apksim = System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") }
    assumeTrue(!apksim || System.getProperties().getProperty("os.name").orEmpty().startsWith("Mac"))
  }

  private val assets get() = InstrumentationRegistry.getInstrumentation().targetContext.assets

  private fun onSurface(block: (Surface) -> Unit) {
    val texture = SurfaceTexture(false)
    val surface = Surface(texture)
    try {
      block(surface)
    } finally {
      surface.release()
      texture.release()
    }
  }

  private fun leaveNoJavaThread(call: String) = onSurface { surface ->
    val before = Thread.getAllStackTraces().keys.toSet()
    assertEquals("ok", NdkThreadFixture.endedThreads(call, assets, surface))
    var more = 0
    for (i in 1..100) {
      more = (Thread.getAllStackTraces().keys - before).size
      if (more < 10) break
      Thread.sleep(50)
    }
    assertTrue("$more Java threads stayed after 30 native threads calling $call ended", more < 10)
  }

  // A library that attaches (again) and keeps the env for its cleanup: the thread stays attached until the library's own
  // DetachCurrentThread, in the fourth round of a pthread key's destructor.
  private fun keptEnvServesTheCleanup(mode: Int, vararg calls: String, noThreadStays: Boolean = true) {
    for (call in calls) {
      onSurface { surface ->
        val before = Thread.getAllStackTraces().keys.toSet()
        assertEquals(call, "ok", NdkThreadFixture.keptEnv(call, mode, assets, surface))
        if (!noThreadStays) return@onSurface
        var more = 0
        for (i in 1..100) {
          more = (Thread.getAllStackTraces().keys - before).size
          if (more < 10) break
          Thread.sleep(50)
        }
        assertTrue("$call: $more Java threads stayed", more < 10)
      }
    }
  }

  private val calls = arrayOf("assets", "window", "buffer", "choreographer", "trace", "sensors", "sles")

  @Test fun anEnvKeptAfterAnNdkCallServesTheCleanup() = tracing { keptEnvServesTheCleanup(0, *calls) }

  @Test
  fun cleanupRegisteredBeforeTheFirstNdkCallHasTheEnvToo() = tracing { keptEnvServesTheCleanup(1, *calls) }

  @Test fun aDestructorThatDetachesAndCallsTheNdkAgain() = keptEnvServesTheCleanup(2, "assets", "window", "sensors")

  // apksim did not attach this one, and so does not detach it: on a Mac it stays.
  @Test
  fun aThreadTheLibraryAttachedBeforeTheNdkCall() = keptEnvServesTheCleanup(3, "assets", noThreadStays = false)

  @Test
  fun aThreadAttachedAgainAndAgainIsDetachedOnce() = onSurface { surface ->
    val detaches = NdkThreadFixture.detachesOfAReattachedThread(assets, surface)
    assertTrue("$detaches detaches", detaches in 0..1)
  }

  @Test fun afterSensors() = leaveNoJavaThread("sensors")

  @Test fun afterAnAsset() = leaveNoJavaThread("assets")

  @Test fun afterAWindow() = leaveNoJavaThread("window")

  @Test fun afterAHardwareBuffer() = leaveNoJavaThread("buffer")

  @Test fun afterAChoreographer() = leaveNoJavaThread("choreographer")

  // A trace section calls into Java only while somebody traces.
  private fun tracing(block: () -> Unit) {
    fun shell(command: String) {
      val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
      ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
    }
    shell("atrace --async_start app")
    try {
      block()
    } finally {
      shell("atrace --async_stop")
    }
  }

  @Test fun afterATraceSection() = tracing { leaveNoJavaThread("trace") }

  @Test fun aLibraryThatAttachesItsThreadItselfKeepsIt() = leaveNoJavaThread("own")

  // The process quits while native threads are still ending: a run of its own (-e ndkQuit true), whose exit is what is
  // checked, since the threads go on for as long as the process does.
  @Test
  fun theProcessQuitsWhileNativeThreadsEnd() {
    assumeTrue("needs -e ndkQuit true", InstrumentationRegistry.getArguments().getString("ndkQuit") == "true")
    val texture = SurfaceTexture(false)
    assertEquals("ok", NdkThreadFixture.keepEnding(assets, Surface(texture)))
  }

  // The app ends its process from a thread apksim attached: a run of its own (-e ndkLeave exit|err|errx|verr|verrx) for
  // each, whose exit status (7) is what is checked. It never ends if the thread's key destructors run under exit().
  @Test
  fun theProcessEndsFromAThreadTheNdkCallAttached() {
    val how = InstrumentationRegistry.getArguments().getString("ndkLeave")
    assumeTrue("needs -e ndkLeave", how != null)
    onSurface { surface -> assertEquals("", NdkThreadFixture.leaveFromAThread(how!!, assets, surface)) }
  }
}
