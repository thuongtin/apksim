package dev.apksim.composeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** System properties in a test run: one property by name and all of them are the same set, and a rule that puts them back can. */
@RunWith(AndroidJUnit4::class)
class SystemPropertiesTest {
  private val keys = listOf("user.home", "user.dir")

  private fun byName() = keys.map { System.getProperty(it) }

  private fun inAll() = keys.map { System.getProperties().getProperty(it) }

  /** As a rule like RestoreSystemProperties does it: a copy installed for the test, the old object put back after. */
  private fun restoring(body: () -> Unit) {
    val old = System.getProperties()
    System.setProperties(Properties().apply { putAll(old) })
    try {
      body()
    } finally {
      System.setProperties(old)
    }
  }

  @Test
  fun setByNameIsReadInAll() {
    val named = byName()
    val all = inAll()
    restoring {
      for (key in keys) {
        System.setProperty(key, "/changed")
        assertEquals(key, "/changed", System.getProperties().getProperty(key))
        assertEquals(key, "/changed", System.getProperty(key))
      }
    }
    assertEquals(named, byName())
    assertEquals(all, inAll())
  }

  @Test
  fun setInAllIsReadByName() {
    val named = byName()
    restoring {
      System.clearProperty("user.home")
      assertNull(System.getProperties().getProperty("user.home"))
      System.getProperties().setProperty("user.home", "/through-all")
      assertEquals("/through-all", System.getProperty("user.home"))
    }
    assertEquals(named, byName())
  }

  @Test
  fun osNameSetByNameIsNotTheMacsInAll() {
    val named = System.getProperty("os.name")
    restoring {
      System.setProperty("os.name", "Changed")
      // A device keeps it fixed; a test run and ART let writes through in places. Never the host's, by either way.
      for (said in listOf(System.getProperty("os.name"), System.getProperties().getProperty("os.name"))) {
        assertTrue(said, said == "Linux" || said == "Changed")
      }
    }
    assertEquals(named, System.getProperty("os.name"))
  }
}
