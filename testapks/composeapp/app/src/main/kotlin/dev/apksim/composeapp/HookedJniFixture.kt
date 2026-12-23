package dev.apksim.composeapp

/**
 * testapks/loader-fixture/hookedjnifixture.c: a library that replaces the thread's JNI function table during its
 * JNI_OnLoad, then looks a class up, traces, and calls [echo].
 */
object HookedJniFixture {
  init { System.loadLibrary("hookedjnifixture") }

  /** 0, or: 1 the class was not found, 2 FindClass or 3 a trace call went through the library's table, 4 [echo] did not work. */
  @JvmStatic external fun check(): Int

  /** Whether a trace was on for the library's trace calls, which do nothing without one. */
  @JvmStatic external fun traced(): Boolean

  @JvmStatic fun echo(s: String): String = s
}
