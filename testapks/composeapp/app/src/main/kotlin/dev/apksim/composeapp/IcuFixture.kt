package dev.apksim.composeapp

/** testapks/loader-fixture/icufixture.c: the device's own ICU libraries, from native code. */
object IcuFixture {
  init { System.loadLibrary("icufixture") }

  /** What is wrong, or nothing; [defaults] gets ICU's default locale and time zone. [version]: ICU's major one. */
  @JvmStatic external fun check(version: Int, defaults: Array<String?>): String

  /** The version in the name of ICU's data file in [folder]: -1 when there is no such folder, 0 when it has no such file. */
  @JvmStatic external fun dataVersion(folder: String): Int
}
