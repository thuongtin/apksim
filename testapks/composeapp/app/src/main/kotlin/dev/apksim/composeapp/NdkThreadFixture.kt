package dev.apksim.composeapp

import android.content.res.AssetManager
import android.view.Surface

/** NDK calls from a library's own threads (testapks/loader-fixture/ndkthreadfixture.c). */
object NdkThreadFixture {
  init {
    System.loadLibrary("ndkthreadfixture")
  }

  /** "ok", or what went wrong: 30 threads that each make [call] and end. */
  external fun endedThreads(call: String, assets: AssetManager, surface: Surface): String

  /** "ok", or what went wrong: threads that use an env they kept as they end, attached in the order of [mode]. */
  external fun keptEnv(call: String, mode: Int, assets: AssetManager, surface: Surface): String

  /** How often apksim detaches, at its end, a thread it attached again and again. */
  external fun detachesOfAReattachedThread(assets: AssetManager, surface: Surface): Int

  /** Starts threads that call the NDK and end for as long as the process lasts. */
  external fun keepEnding(assets: AssetManager, surface: Surface): String

  /** Ends the process with status 7 by [how] (exit, err, errx, verr, verrx) on a thread that made an NDK call. */
  external fun leaveFromAThread(how: String, assets: AssetManager, surface: Surface): String
}
