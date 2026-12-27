package dev.apksim.composeapp

/** Android's 128-bit long double from native code (testapks/loader-fixture/quadfixture.c). */
object QuadFixture {
  init {
    System.loadLibrary("quadfixture")
  }

  /** "ok", or the first thing that is not as Android's: of the "functions", the "environment" or the "texts". */
  external fun check(part: String): String
}
