package dev.apksim.composeapp

/** testapks/loader-fixture/stringfixture.c: JNI's UTF-8 functions. */
object StringFixture {
  init { System.loadLibrary("stringfixture") }

  /** GetStringUTFChars. */
  @JvmStatic external fun chars(text: String): ByteArray

  /** GetStringUTFLength. */
  @JvmStatic external fun length(text: String): Int

  /** GetStringUTFRegion into a buffer of 0x55: its first [room] bytes. */
  @JvmStatic external fun region(text: String, start: Int, length: Int, room: Int): ByteArray

  /** NewStringUTF. */
  @JvmStatic external fun make(utf: ByteArray): String

  /** ThrowNew of an IllegalStateException with what GetStringUTFChars gives. */
  @JvmStatic external fun raise(message: String)

  /** Exported by the library, under a name outside the BMP. */
  @JvmStatic external fun `𐐷`(): Int
}
