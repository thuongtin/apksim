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

/** Native threads that called the NDK, or attached themselves, leave no Java thread once they have ended. */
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

  // [block] ends 30 native threads. Other Java threads may start meanwhile: a few more are not its.
  private fun noThreadStays(what: String, block: () -> Unit) {
    val before = Thread.getAllStackTraces().keys.toSet()
    block()
    var more = 0
    for (i in 1..100) {
      more = (Thread.getAllStackTraces().keys - before).size
      if (more < 10) break
      Thread.sleep(50)
    }
    assertTrue("$more Java threads stayed after 30 native threads ended: $what", more < 10)
  }

  private fun leaveNoJavaThread(call: String) = onSurface { surface ->
    noThreadStays(call) { assertEquals("ok", NdkThreadFixture.endedThreads(call, assets, surface)) }
  }

  // A library that attaches (again) and keeps the env for its cleanup: the thread stays attached until the library's own
  // DetachCurrentThread, in the fourth round of a pthread key's destructor.
  private fun keptEnvServesTheCleanup(mode: Int, vararg calls: String) {
    for (call in calls) {
      onSurface { surface ->
        noThreadStays(call) { assertEquals(call, "ok", NdkThreadFixture.keptEnv(call, mode, assets, surface)) }
      }
    }
  }

  private val calls = arrayOf("assets", "window", "buffer", "choreographer", "trace", "sensors", "sles")

  @Test fun anEnvKeptAfterAnNdkCallServesTheCleanup() = tracing { keptEnvServesTheCleanup(0, *calls) }

  @Test
  fun cleanupRegisteredBeforeTheFirstNdkCallHasTheEnvToo() = tracing { keptEnvServesTheCleanup(1, *calls) }

  @Test fun aDestructorThatDetachesAndCallsTheNdkAgain() = keptEnvServesTheCleanup(2, "assets", "window", "sensors")

  @Test fun aThreadTheLibraryAttachedBeforeTheNdkCall() = keptEnvServesTheCleanup(3, "assets")

  // A thread the library attaches itself and detaches in a pthread key's destructor, as the NDK's JNI tips say to. Its
  // threads have been joined, so what is still a Java thread then stays one.
  private fun ownThreadsLeaveNone(how: String) = onSurface { surface ->
    noThreadStays(how) {
      assertEquals("ok", NdkThreadFixture.ownThreads(how, ThreadGroup("own-group"), assets, surface))
    }
    val stayed = Thread.getAllStackTraces().keys.count { it.name == "own-attached" }
    assertEquals("Java threads that stayed after 30 native threads ended", 0, stayed)
  }

  @Test fun aKeysDestructorDetachesItsThread() = ownThreadsLeaveNone("attach")

  @Test fun aKeysDestructorDetachesItsDaemonThread() = ownThreadsLeaveNone("daemon")

  /** The process ended here: the JVM no longer knew the thread that asked it for memory. */
  @Test fun aKeysDestructorAllocatesInJava() = ownThreadsLeaveNone("allocates")

  @Test fun aKeysValueSetBeforeTheThreadIsAttached() = ownThreadsLeaveNone("key-first")

  @Test fun aThreadAttachedAgainAndAgainIsCleanedUpOnce() = ownThreadsLeaveNone("again")

  @Test fun aThreadAttachedAfterAnNdkCall() = ownThreadsLeaveNone("ndk-first")

  @Test fun aKeysDestructorThatCallsTheNdkOnceDetached() = ownThreadsLeaveNone("ndk")

  @Test fun aKeysDestructorThatAttachesItsThread() = ownThreadsLeaveNone("attaches")

  @Test fun aKeysDestructorThatSetsItsValueAgainRunsFourTimes() = ownThreadsLeaveNone("resets")

  @Test
  fun aJavaThreadsKeysAreCleanedUpAfterIt() {
    val thread = Thread { NdkThreadFixture.setOnAJavaThread() }
    thread.start()
    thread.join()
    assertEquals("ok", NdkThreadFixture.afterTheJavaThread())
  }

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
