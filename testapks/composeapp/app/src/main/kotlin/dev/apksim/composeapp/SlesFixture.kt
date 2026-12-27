package dev.apksim.composeapp

/** OpenSL ES from native code (testapks/loader-fixture/slesfixture.c). */
object SlesFixture {
  init {
    System.loadLibrary("slesfixture")
  }

  /** "ok", or the first thing that is not as Android's: of the "objects", a player's samples or the "record"er. */
  external fun check(part: String): String
}
