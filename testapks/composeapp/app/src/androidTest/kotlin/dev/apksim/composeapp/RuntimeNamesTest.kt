package dev.apksim.composeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** What an app reads of its runtime is Android's (libcore's AndroidHardcodedSystemProperties), not the Mac's JVM. */
@RunWith(AndroidJUnit4::class)
class RuntimeNamesTest {
  @Test
  fun theSystemPropertiesAreAndroids() {
    val expected = mapOf(
      "java.specification.vendor" to "The Android Project", "java.vm.specification.vendor" to "The Android Project",
      "java.vendor" to "The Android Project", "java.vm.vendor" to "The Android Project",
      "java.specification.name" to "Dalvik Core Library", "java.specification.version" to "0.9",
      "java.vm.name" to "Dalvik", "java.vm.version" to "2.1.0", "java.version" to "0", "os.name" to "Linux",
      "java.runtime.name" to "Android Runtime", "java.class.version" to "50.0")
    assertEquals(expected, expected.mapValues { System.getProperty(it.key) })
    assertNull(System.getProperty("java.vm.info"))
    assertEquals("mine", System.getProperty("java.vm.info", "mine"))
  }

  @Test
  fun aPropertyTheAppSetsIsRead() {
    System.setProperty("dev.apksim.composeapp.own", "1")
    assertEquals("1", System.getProperty("dev.apksim.composeapp.own"))
    System.clearProperty("dev.apksim.composeapp.own")
    assertNull(System.getProperty("dev.apksim.composeapp.own"))
  }
}
