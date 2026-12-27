package dev.apksim.composeapp

/** libandroid's ASensor* from native code (testapks/loader-fixture/sensorfixture.c). */
object SensorFixture {
  init {
    System.loadLibrary("sensorfixture")
  }

  /** "ok", or the first thing that is not as Android's; on a thread without a Java Looper. */
  external fun check(): String

  /** "ok" after threads of the library's own that asked for the sensors, and a call with an exception pending. */
  external fun threads(): String
}
