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

  @Test fun afterAnAsset() = leaveNoJavaThread("assets")

  @Test fun afterAWindow() = leaveNoJavaThread("window")

  @Test fun afterAHardwareBuffer() = leaveNoJavaThread("buffer")

  @Test fun afterAChoreographer() = leaveNoJavaThread("choreographer")

  @Test
  fun afterATraceSection() {
    fun shell(command: String) {
      val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
      ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
    }
    shell("atrace --async_start app")
    try {
      leaveNoJavaThread("trace")
    } finally {
      shell("atrace --async_stop")
    }
  }

  @Test fun aLibraryThatAttachesItsThreadItselfKeepsIt() = leaveNoJavaThread("own")

  // The process quits while native threads are still ending: a run of its own (-e ndkQuit true), whose exit is what is
  // checked, since the threads go on for as long as the process does.
  @Test
  fun theProcessQuitsWhileNativeThreadsEnd() {
    assumeTrue("needs -e ndkQuit true", InstrumentationRegistry.getArguments().getString("ndkQuit") == "true")
    val texture = SurfaceTexture(false)
    assertEquals("ok", NdkThreadFixture.keepEnding(assets, Surface(texture)))
  }
}
