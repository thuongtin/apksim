package dev.apksim.composeapp

import android.app.UiModeManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * apksim://uimode: what kind of device the app is told it is on and its night mode, in Application.onCreate (recorded
 * by ComposeApp) and now; "Night" is the app's own setNightMode. scripts/slot-check.sh drives it. "display now" is its
 * size in pixels from the three places apps read it (scripts/display-size-check.py).
 */
class UiModeActivity : ComponentActivity() {
  private var now by mutableStateOf("")
  private var display by mutableStateOf("")

  private fun read() {
    now = ComposeApp.describeUi(this) + " setting=" + Settings.Secure.getString(contentResolver, "ui_night_mode")
    val metrics = resources.displayMetrics
    val real = android.graphics.Point()
    @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealSize(real)
    val window = if (android.os.Build.VERSION.SDK_INT >= 30) windowManager.currentWindowMetrics.bounds else null
    display = "metrics=${metrics.widthPixels}x${metrics.heightPixels} real=${real.x}x${real.y}" +
      if (window != null) " window=${window.width()}x${window.height()}" else ""
  }

  override fun onCreate(savedInstanceState: android.os.Bundle?) {
    super.onCreate(savedInstanceState)
    read()
    setContent {
      MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
          Column(Modifier.padding(24.dp)) {
            Text("ui at app start: ${ComposeApp.uiAtCreate}")
            Text("ui now: $now")
            Text("display now: $display")
            Button(onClick = { getSystemService(UiModeManager::class.java).nightMode = UiModeManager.MODE_NIGHT_YES; read() }) { Text("Night") }
            Button(onClick = { read() }) { Text("Read again") }
          }
        }
      }
    }
  }
}
