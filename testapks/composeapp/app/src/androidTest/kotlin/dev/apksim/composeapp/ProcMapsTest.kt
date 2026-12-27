package dev.apksim.composeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/** /proc/self/maps: on a Mac only there with --proc-maps (scripts/native-loader-check.sh runs it so). */
@RunWith(AndroidJUnit4::class)
class ProcMapsTest {
  @get:Rule val timeout: Timeout = Timeout.seconds(60)

  private val maps = File("/proc/self/maps")

  private val mac = System.getProperties().getProperty("os.name").orEmpty().startsWith("Mac")

  @Before fun thereIsOne() = assumeTrue("no $maps", maps.exists())

  /** The format, each library's addresses, protections as they change; by system call, open and stdio, in small pieces. */
  @Test
  fun nativeCodeReadsItsOwnMemory() {
    val said = MapsFixture.check()
    println("maps: $said")
    assertTrue(said, said.startsWith("ok: "))
  }

  @Test
  fun javaReadsIt() {
    MapsFixture.check()  // the library is there
    val line = Regex("[0-9a-f]{8,}-[0-9a-f]{8,} [r-][w-][x-][ps] [0-9a-f]{8,} [0-9a-f]{2,}:[0-9a-f]{2,} \\d+ .*")
    val pieces = StringBuilder()
    FileInputStream(maps).use { s ->
      val b = ByteArray(11)
      while (true) { val n = s.read(b); if (n < 0) break; pieces.append(String(b, 0, n, Charsets.ISO_8859_1)) }
    }
    for (lines in listOf(maps.readLines(), pieces.toString().trimEnd('\n').split("\n"))) {
      assertEquals(emptyList<String>(), lines.filterNot { line.matches(it) })
      assertTrue("the library's lines", lines.count { it.endsWith(" libmapsfixture.so") } >= 2)
    }
    if (mac) {
      // The app's own files under the names a device gives them; its APK is mapped by the runtime already.
      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val own = File(context.filesDir, "mapped.bin").apply { writeBytes(ByteArray(16384) { 1 }) }
      RandomAccessFile(own, "r").use { f ->
        f.channel.map(FileChannel.MapMode.READ_ONLY, 0, 16384).load()
        val names = maps.readLines().map { it.substringAfterLast(' ') }.toSet()
        assertTrue(names.toString(), "/data/data/${context.packageName}/files/mapped.bin" in names)
        assertTrue(names.toString(), "/data/app/${context.packageName}/base.apk" in names)
      }
      // What runs the app is in it as it is, under its own name, and no folder of the Mac's user.
      val text = maps.readText()
      assertTrue("the JVM", text.contains(" libjvm.dylib\n"))
      assertEquals(emptyList<String>(), text.lines().filter { it.contains(" /Users/") || it.contains(" /Volumes/") })
    }
  }
}
