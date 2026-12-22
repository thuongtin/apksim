package dev.apksim.composeapp

import dalvik.annotation.optimization.CriticalNative

/** `@CriticalNative` methods of libcriticalfixture.so (testapks/loader-fixture/criticalfixture.c), found by their names. */
object CriticalFixture {
  init {
    System.loadLibrary("criticalfixture")
  }

  /** The address of a long in the library. */
  @JvmStatic @CriticalNative external fun cell(): Long

  @JvmStatic @CriticalNative external fun store(cell: Long, value: Long)

  @JvmStatic @CriticalNative external fun load(cell: Long): Long
}

/** The ones the library registers in its JNI_OnLoad. */
object CriticalMethods {
  init {
    CriticalMethodsProbe.initialized = true
  }

  @JvmStatic @CriticalNative external fun six(a: Int, b: Long, c: Int, d: Long, e: Int, f: Long): Int

  @JvmStatic @CriticalNative
  external fun eight(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Byte, h: Short): Long

  @JvmStatic @CriticalNative
  external fun mixed(
    a: Byte, p: Double, b: Short, q: Float, c: Char, r: Double, d: Boolean, s: Float, e: Int, t: Double, f: Long, u: Float,
    g: Byte, v: Double, h: Short, w: Float, i: Int, x: Float, j: Byte, y: Double, k: Long,
  ): Double

  @JvmStatic @CriticalNative external fun half(x: Float): Float

  @JvmStatic @CriticalNative external fun negative(x: Int): Boolean

  @JvmStatic external fun ordinary(x: Int): Int
}

object CriticalMethodsProbe {
  @JvmField var initialized = false
}
