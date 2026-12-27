package dev.apksim.composeapp

import android.content.res.Configuration
import android.content.res.Resources
import android.util.TypedValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Theme.rebase looks a theme's styles up again for the configuration its resources have now: what AppCompat calls, and
 * the framework too, when an activity handles the change itself.
 */
@RunWith(AndroidJUnit4::class)
class ThemeRebaseTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  private fun configuration(night: Boolean) = Configuration(context.resources.configuration).apply {
    uiMode = Configuration.UI_MODE_TYPE_NORMAL or if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
  }

  private fun Resources.Theme.isLight() =
    TypedValue().also { assertTrue(resolveAttribute(android.R.attr.isLightTheme, it, true)) }.data != 0

  @Test fun aRebasedThemeFollowsTheConfiguration() {
    val resources = context.createConfigurationContext(configuration(night = false)).resources
    val theme = resources.newTheme().apply { applyStyle(android.R.style.Theme_DeviceDefault_DayNight, true) }
    assertEquals("by day", true, theme.isLight())
    for (night in listOf(true, false)) {
      @Suppress("DEPRECATION") resources.updateConfiguration(configuration(night), resources.displayMetrics)
      theme.rebase()
      assertEquals("night $night", !night, theme.isLight())
    }
    theme.applyStyle(android.R.style.Theme_Black, true)
    assertEquals("a style applied after it", false, theme.isLight())
    theme.rebase()
    assertEquals("all its styles, in their order", false, theme.isLight())
  }
}
