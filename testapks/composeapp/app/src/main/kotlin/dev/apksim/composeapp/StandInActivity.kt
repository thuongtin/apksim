package dev.apksim.composeapp

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import java.util.Collections

/**
 * apksim://standin: what [ComposeAppComponentFactory] answers for a component of the manifest that no class of the APK is
 * named after ([COMPONENT]), as an app does that unpacks its own dex files at its first launch: this splash activity until
 * they are there, and after [recreate] the real one, [Replaced]. Neither class is in the manifest.
 */
class StandInActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(TextView(this).apply {
      gravity = Gravity.CENTER
      text = "standin: splash for ${componentName.shortClassName}, tap to go on"
      setOnClickListener {
        unpacked = true
        recreate()
      }
    })
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(FROM, "splash")
  }

  class Replaced : Activity() {
    var restoredFrom: String? = null
    var newIntents = 0

    override fun onCreate(savedInstanceState: Bundle?) {
      super.onCreate(savedInstanceState)
      restoredFrom = savedInstanceState?.getString(FROM)
      setContentView(TextView(this).apply {
        gravity = Gravity.CENTER
        text = "standin: real for ${componentName.shortClassName}, state from $restoredFrom"
      })
    }

    override fun onNewIntent(intent: Intent?) {
      super.onNewIntent(intent)
      newIntents++
    }
  }

  companion object {
    const val COMPONENT = "dev.apksim.composeapp.NotInThisApkActivity"
    private const val FROM = "from"

    /** Whether the factory answers the real activity. */
    @Volatile var unpacked = false

    /** A class the factory loads first, as one that injects a dependency. */
    @Volatile var needs: String? = null

    /** The class names the factory was asked for, one entry for each time. */
    val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())
  }
}
