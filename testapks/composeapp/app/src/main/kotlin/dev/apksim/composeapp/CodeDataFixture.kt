package dev.apksim.composeapp

/** testapks/loader-fixture/codedatafixture.c: data that has the bytes of instructions, in the library's executable segment. */
object CodeDataFixture {
  init {
    System.loadLibrary("codedatafixture")
  }

  @JvmStatic external fun word(i: Int): Int

  @JvmStatic external fun guarded(n: Int): Int
}
