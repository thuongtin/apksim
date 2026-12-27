package dev.apksim.composeapp

import android.Manifest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** OpenSL ES players and recorders of native code: their sound keeps time, whether or not it is heard. */
@RunWith(AndroidJUnit4::class)
class OpenSlesTest {
  private fun check(part: String) = assertEquals("ok", SlesFixture.check(part))

  @Test fun anEngineItsMixAndTheirInterfaces() = check("objects")

  @Test fun aPlayerOfShortsKeepsTime() = check("shorts")

  @Test fun aPlayerOfBytesKeepsTime() = check("bytes")

  @Test fun aPlayerOfFloatsKeepsTime() = check("floats")

  @Test fun aPlayerOf24BitsKeepsTime() = check("24 bits")

  @Test
  fun aRecorderFillsItsQueue() {
    assumeTrue("needs --mic synthetic", InstrumentationRegistry.getArguments().getString("mic") == "synthetic")
    InstrumentationRegistry.getInstrumentation().run {
      uiAutomation.grantRuntimePermission(targetContext.packageName, Manifest.permission.RECORD_AUDIO)
    }
    check("record")
  }

  @Test
  fun aRecorderWithoutAMicrophoneIsRefused() {
    assumeTrue(System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    assumeTrue(InstrumentationRegistry.getArguments().getString("mic") == null)
    check("no microphone")
  }
}
