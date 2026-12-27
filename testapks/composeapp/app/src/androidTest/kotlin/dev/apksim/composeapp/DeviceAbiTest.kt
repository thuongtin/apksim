package dev.apksim.composeapp

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Debug
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The CPU the device names is the one the app's native libraries run on, from attachBaseContext on: a native library
 * loader or an SDK looks for its own ABI there and gives up on a device that lacks it.
 */
@RunWith(AndroidJUnit4::class)
class DeviceAbiTest {
  /** The ABI of this process, by the JVM's own name for the CPU, which on x86 is "amd64" on Linux and "x86_64" on a Mac. */
  private val abi = when (val arch = System.getProperty("os.arch")) {
    "aarch64" -> "arm64-v8a"
    "x86_64", "amd64" -> "x86_64"
    else -> error("os.arch $arch")
  }

  @Test
  fun theProcesssAbiIsTheDevicesFirst() {
    assertTrue(Process.is64Bit())
    assertEquals(abi, Build.SUPPORTED_ABIS.first())
    assertEquals(abi, Build.SUPPORTED_64_BIT_ABIS.first())
    assertArrayEquals(Build.SUPPORTED_ABIS, Build.SUPPORTED_64_BIT_ABIS + Build.SUPPORTED_32_BIT_ABIS)
    assertTrue(Build.SUPPORTED_32_BIT_ABIS.none { "64" in it })
    @Suppress("DEPRECATION")
    assertEquals(abi, Build.CPU_ABI)
  }

  @Test
  fun theAbisAreThereInAttachBaseContext() {
    assertEquals(abi, ComposeApp.abisAtAttach?.first())
    assertEquals(Build.SUPPORTED_ABIS.toList(), ComposeApp.abisAtAttach)
  }

  /** What native library loaders read by reflection. Hidden API, so on apksim only. */
  @Test
  @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
  fun theHiddenNamesOfTheAbiAgree() {
    assumeTrue("hidden API", Build.FINGERPRINT == "robolectric")
    val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
    assertEquals(abi, get.invoke(null, "ro.product.cpu.abi"))
    assertEquals(abi, get.invoke(null, "ro.product.cpu.abilist"))
    assertEquals(abi, get.invoke(null, "ro.product.cpu.abilist64"))
    assertEquals("", get.invoke(null, "ro.product.cpu.abilist32"))
    val runtime = Class.forName("dalvik.system.VMRuntime")
    assertEquals(if (abi == "arm64-v8a") "arm64" else abi, runtime.getMethod("getCurrentInstructionSet").invoke(null))
    val info = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo
    assertEquals(abi, ApplicationInfo::class.java.getField("primaryCpuAbi").get(info))
  }

  /** The runtime's names for itself. A native library loader puts the instruction set into a path. Hidden API too. */
  @Test
  @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
  fun theRuntimeNamesItself() {
    assumeTrue("hidden API", Build.FINGERPRINT == "robolectric")
    val type = Class.forName("dalvik.system.VMRuntime")
    val runtime = type.getMethod("getRuntime").invoke(null)
    fun name(of: String) = type.getMethod(of).invoke(runtime)
    assertEquals(type.getMethod("getCurrentInstructionSet").invoke(null), name("vmInstructionSet"))
    assertEquals(System.getProperty("java.vm.version"), name("vmVersion"))
    assertEquals("libart.so", name("vmLibrary"))
    assertEquals(".", name("classPath"))
  }

  /** A device has a number for each of these; a memory monitor that reads them failed at every turn on a null. */
  @Test
  fun theRuntimesCountersAreNumbers() {
    val names = listOf("gc-count", "gc-time", "bytes-allocated", "bytes-freed", "blocking-gc-count", "blocking-gc-time")
    for (name in names) assertTrue(name, Debug.getRuntimeStat("art.gc.$name").toLong() >= 0)
    assertNull(Debug.getRuntimeStat("art.gc.no-such-thing"))
    val all = Debug.getRuntimeStats()
    for (name in names) assertTrue("$name in $all", all.getValue("art.gc.$name").toLong() >= 0)
    val count = Debug.getRuntimeStat("art.gc.gc-count").toLong()
    val allocated = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
    val kept = ByteArray(4 shl 20)
    Runtime.getRuntime().gc()
    val counted = Debug.getRuntimeStat("art.gc.gc-count").toLong()
    assertTrue("collections: $count, then $counted", counted > count)
    val now = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
    assertTrue("bytes: $allocated, then $now", now >= allocated + kept.size)
  }

  @Test
  fun aThreadKnowsItsProcessorTime() {
    val before = Debug.threadCpuTimeNanos()
    var x = 1L
    val until = System.nanoTime() + 50_000_000
    while (System.nanoTime() < until) x = x * 31 + 7
    assertTrue("$x", Debug.threadCpuTimeNanos() - before > 1_000_000)
  }
}
