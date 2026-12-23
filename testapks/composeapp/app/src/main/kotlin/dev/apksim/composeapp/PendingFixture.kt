package dev.apksim.composeapp

import android.content.res.AssetManager

/** testapks/loader-fixture/pendingfixture.c: NDK functions called with an exception of the app's pending. */
object PendingFixture {
  init { System.loadLibrary("pendingfixture") }

  val functions = listOf("ATrace_beginSection", "ATrace_endSection", "ATrace_beginAsyncSection", "ATrace_endAsyncSection",
    "ATrace_setCounter", "ALooper_forThread", "AAssetManager_open", "AAssetManager_openDir", "AAsset_openFileDescriptor",
    "AndroidBitmap_compress")

  /** Throws [thrown] in native code, then calls [function] and returns: [thrown] is to come out. [worked] 0: the call did its work. */
  @JvmStatic external fun call(function: String, thrown: Throwable, assets: AssetManager, worked: BooleanArray)

  /** Whether a trace is running: without one the ATrace functions call nothing. */
  @JvmStatic external fun traced(): Boolean
}
