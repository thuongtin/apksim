package dev.apksim.composeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * /proc/self/maps in a forked child. A class of its own, run in a process of its own (scripts/native-loader-check.sh):
 * after the fork, ProcMapsTest's names in this process are not to be relied on.
 */
@RunWith(AndroidJUnit4::class)
class ProcMapsForkTest {
  @get:Rule val timeout: Timeout = Timeout.seconds(60)

  @Test
  fun aForkedChildReadsItsOwnAtOnce() {
    assumeTrue("no /proc/self/maps", File("/proc/self/maps").exists())
    val said = MapsFixture.forked()
    assertTrue(said, said.startsWith("ok: "))
  }
}
