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

  /** Starts threads that call the NDK and end for as long as the process lasts. */
  external fun keepEnding(assets: AssetManager, surface: Surface): String
}
