package dev.apksim.composeapp

/** testapks/loader-fixture/codedatafixture.c: data that has the bytes of instructions, in the library's executable segment. */
object CodeDataFixture {
  init {
    System.loadLibrary("codedatafixture")
    System.loadLibrary("codedataoverlapfixture")
  }

  @JvmStatic external fun word(i: Int): Int

  @JvmStatic external fun guarded(n: Int): Int

  /** From libcodedataoverlapfixture.so, whose code a data section's header covers too. */
  @JvmStatic external fun threadPointer(): Long
}
