package dev.apksim.composeapp

/** /proc/self/maps as native code reads it: libmapsfixture.so (testapks/loader-fixture/mapsfixture.c), for ProcMapsTest. */
object MapsFixture {
  init {
    System.loadLibrary("mapsfixture")
  }

  /** "ok: ..." or what is wrong. */
  external fun check(): String
}
