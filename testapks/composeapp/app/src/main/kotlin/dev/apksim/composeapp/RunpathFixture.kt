package dev.apksim.composeapp

/** testapks/loader-fixture/runpathfixture.c: libraries in a folder of the app's that find each other by their DT_RUNPATH. */
object RunpathFixture {
  fun load(path: String) = System.load(path)

  @JvmStatic external fun answer(): Int
}
