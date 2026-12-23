package dev.apksim.composeapp

/** testapks/loader-fixture/icufixture.c: the device's own ICU libraries, from native code. */
object IcuFixture {
  init { System.loadLibrary("icufixture") }

  /** What is wrong, or nothing; [defaults] gets ICU's default locale and time zone. [version]: ICU's major one. */
  @JvmStatic external fun check(version: Int, defaults: Array<String?>): String
}
