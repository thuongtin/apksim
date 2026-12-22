package dev.apksim.composeapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** What the manifest's receivers below did, kept outside them so that reading it does not load their classes. */
object ManifestReceiverLog {
  /** The classes the app's AppComponentFactory was asked for. */
  val asked = CopyOnWriteArrayList<String>()
  val made = CopyOnWriteArrayList<BroadcastReceiver>()
  val got = CopyOnWriteArrayList<String>()
}

/** Declared in the manifest and made by the system for each broadcast; answers an ordered one. */
class CountedReceiver : BroadcastReceiver() {
  init {
    ManifestReceiverLog.made += this
  }

  override fun onReceive(context: Context, intent: Intent) {
    ManifestReceiverLog.got += intent.getStringExtra("n") ?: "?"
    if (!isOrderedBroadcast) return
    when (intent.getStringExtra("answer")) {
      "now" -> setResult(7, "now", null)
      "stop" -> abortBroadcast()
      "later" -> {
        val result = goAsync()
        thread {
          Thread.sleep(50)
          result.setResult(9, "later", null)
          result.finish()
        }
      }
    }
  }
}

/** Cannot be made, as one that extends a class only some devices have: no launch and no other broadcast may need it. */
class UnmakeableReceiver : BroadcastReceiver() {
  init {
    throw NoClassDefFoundError("a class this device does not have")
  }

  override fun onReceive(context: Context, intent: Intent) = Unit
}
