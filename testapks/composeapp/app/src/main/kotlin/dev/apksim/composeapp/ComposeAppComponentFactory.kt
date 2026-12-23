package dev.apksim.composeapp

import android.app.Activity
import android.app.AppComponentFactory
import android.content.BroadcastReceiver
import android.content.Intent
import androidx.annotation.RequiresApi

/**
 * Instantiates [InjectedActivity] through its non-empty constructor (issue 867: constructor-injected activities
 * have no default no-arg constructor and must be created via AppComponentFactory on launch, configuration changes
 * and recreate).
 *
 * It also stands in for a component whose class the app does not have (yet): see [StandInActivity].
 */
@RequiresApi(28)
class ComposeAppComponentFactory : AppComponentFactory() {
  override fun instantiateActivity(cl: ClassLoader, className: String, intent: Intent?): Activity {
    if (className == InjectedActivity::class.java.name) {
      return InjectedActivity(INJECTED_TAG)
    }
    if (className == StandInActivity.COMPONENT) {
      StandInActivity.asked += className
      StandInActivity.needs?.let { cl.loadClass(it) }
      return if (StandInActivity.unpacked) StandInActivity.Replaced() else StandInActivity()
    }
    return super.instantiateActivity(cl, className, intent)
  }

  override fun instantiateReceiver(cl: ClassLoader, className: String, intent: Intent?): BroadcastReceiver {
    ManifestReceiverLog.asked += className
    return super.instantiateReceiver(cl, className, intent)
  }

  companion object {
    const val INJECTED_TAG = "from-factory"

    /** What this class's static initializer finds of the app: the first of the app's code to run in its process. */
    val boundAtClassInit: String = BoundApp.describe()
  }
}
