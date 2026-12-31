package dev.apksim.composeapp

import android.content.res.AssetManager

/**
 * The native library testapks/loader-fixture builds (libloaderfixture.so): checks of what apksim's ELF loader and
 * bionic shims must get right for Android code. Each returns "ok" or what went wrong. NativeLoaderTest runs them.
 */
object LoaderFixture {
  init {
    System.loadLibrary("loaderfixture")
  }

  external fun glVersion(): String?

  /** One of stackGuard, tls, mutex, cond, threadAttr, barrier, setjmp, zlib, ioctl, rtldNext, assignable, utf, utfInvalid, utfThrow, utfThrowInvalid, looperThread, looperJava*. */
  external fun check(name: String): String

  /**
   * Bionic calls whose structs, constants or calling convention differ from the host's, in [dir] (a writable folder):
   * uname, statfs, times, termios, sigaltstack, rlimits, multibyte, files, signals, variadics, wideText, dlopen, numbers, locale, glob, text, longCall,
   * transfers, processors, kernelFiles, ownMemory, walk, fts, ftsDevice, sharedMemory, signalMasks, signalQueue,
   * signalfd, processSignals, forkedSignals; `blockAll` and `unblockAll` change the calling thread's signal mask; `unimplemented`
   * says "none" when dlopen finds none of the system libraries apksim has nothing of.
   */
  external fun checkLibc(name: String, dir: String): String

  /** What native code reads about the device: "prop:NAME", "cpus", "affinity", "memory" (KB) or "release" (uname). */
  external fun deviceFact(name: String): String

  /** ASharedMemory_dupFromJava: a descriptor to close, or -1. */
  external fun sharedFromJava(memory: Any?): Int

  /** ASharedMemory_create: a descriptor. */
  external fun sharedCreate(size: Int): Int

  external fun sharedSize(fd: Int): Int

  /** ASharedMemory_setProt: 0 or the errno. */
  external fun sharedProtect(fd: Int, prot: Int): Int

  /** fcntl(F_GET_SEALS): the seals, or minus the errno. */
  external fun sharedSeals(fd: Int): Int

  /** The first byte of a new map of the region, which is then set to [value] unless that is 0; or minus mmap's errno. */
  external fun sharedByte(fd: Int, value: Int): Int

  /** Bionic-only fortified stdio/unistd calls, h_errno and ATrace, on a file in [dir] (a writable folder). */
  external fun bionicExtras(dir: String): String

  /** The fortified file, socket, poll and copy calls Cronet and libuv import, on a file in [dir] (a writable folder). */
  external fun fortifiedIo(dir: String): String

  /**
   * Recurses in native code until the stack runs out, on the calling thread or ([ownThread]) on one the library
   * starts with pthread_create: ends the process (issue 876).
   */
  external fun overflowStack(ownThread: Boolean): Int

  external fun stackArgs(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int): Int

  /**
   * Of each group n: whether it is odd, -n, -300 - n, n << 33, -n, n + 0.25 and n + 0.5; then this object. The first group
   * that did not arrive so, from 1, or 0.
   */
  external fun manyStackArgs(
    b0: Boolean, i0: Int, h0: Short, l0: Long, y0: Byte, f0: Float, d0: Double, b1: Boolean, i1: Int, h1: Short, l1: Long,
    y1: Byte, f1: Float, d1: Double, b2: Boolean, i2: Int, h2: Short, l2: Long, y2: Byte, f2: Float, d2: Double, b3: Boolean,
    i3: Int, h3: Short, l3: Long, y3: Byte, f3: Float, d3: Double, b4: Boolean, i4: Int, h4: Short, l4: Long, y4: Byte,
    f4: Float, d4: Double, b5: Boolean, i5: Int, h5: Short, l5: Long, y5: Byte, f5: Float, d5: Double, b6: Boolean, i6: Int,
    h6: Short, l6: Long, y6: Byte, f6: Float, d6: Double, b7: Boolean, i7: Int, h7: Short, l7: Long, y7: Byte, f7: Float,
    d7: Double, b8: Boolean, i8: Int, h8: Short, l8: Long, y8: Byte, f8: Float, d8: Double, b9: Boolean, i9: Int, h9: Short,
    l9: Long, y9: Byte, f9: Float, d9: Double, b10: Boolean, i10: Int, h10: Short, l10: Long, y10: Byte, f10: Float,
    d10: Double, b11: Boolean, i11: Int, h11: Short, l11: Long, y11: Byte, f11: Float, d11: Double, b12: Boolean, i12: Int,
    h12: Short, l12: Long, y12: Byte, f12: Float, d12: Double, b13: Boolean, i13: Int, h13: Short, l13: Long, y13: Byte,
    f13: Float, d13: Double, last: Any,
  ): Int

  /** More arguments than native code's calls carried once (`checkLibc("longCall")`): whether each is its own number. */
  @JvmStatic fun many(
    p0: Int, p1: Int, p2: Int, p3: Int, p4: Int, p5: Int, p6: Int, p7: Int, p8: Int, p9: Int,
    p10: Int, p11: Int, p12: Int, p13: Int, p14: Int, p15: Int, p16: Int, p17: Int, p18: Int, p19: Int,
    p20: Int, p21: Int, p22: Int, p23: Int, p24: Int, p25: Int, p26: Int, p27: Int, p28: Int, p29: Int,
    p30: Int, p31: Int, p32: Int, p33: Int, p34: Int, p35: Int, p36: Int, p37: Int, p38: Int, p39: Int,
    p40: Int, p41: Int, p42: Int, p43: Int, p44: Int, p45: Int, p46: Int, p47: Int, p48: Int, p49: Int,
    p50: Int, p51: Int, p52: Int, p53: Int, p54: Int, p55: Int, p56: Int, p57: Int, p58: Int, p59: Int,
    p60: Int, p61: Int, p62: Int, p63: Int, p64: Int, p65: Int, p66: Int, p67: Int, p68: Int, p69: Int,
    p70: Int, p71: Int, p72: Int, p73: Int, p74: Int, p75: Int, p76: Int, p77: Int, p78: Int, p79: Int,
    p80: Int, p81: Int, p82: Int, p83: Int, p84: Int, p85: Int, p86: Int, p87: Int, p88: Int, p89: Int,
    p90: Int, p91: Int, p92: Int, p93: Int, p94: Int, p95: Int, p96: Int, p97: Int, p98: Int, p99: Int,
  ): Boolean = intArrayOf(
    p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, p13, p14, p15, p16, p17, p18, p19,
    p20, p21, p22, p23, p24, p25, p26, p27, p28, p29, p30, p31, p32, p33, p34, p35, p36, p37, p38, p39,
    p40, p41, p42, p43, p44, p45, p46, p47, p48, p49, p50, p51, p52, p53, p54, p55, p56, p57, p58, p59,
    p60, p61, p62, p63, p64, p65, p66, p67, p68, p69, p70, p71, p72, p73, p74, p75, p76, p77, p78, p79,
    p80, p81, p82, p83, p84, p85, p86, p87, p88, p89, p90, p91, p92, p93, p94, p95, p96, p97, p98, p99,
  ).withIndex().all { (i, v) -> i == v }

  external fun loadA(loader: ClassLoader, name: String): Class<*>
  external fun load(loader: ClassLoader, name: String): Class<*>

  /** The loader's own `findClass`, by ClassLoader's method id when [base], else by that of the loader's class. */
  external fun find(loader: ClassLoader, name: String, base: Boolean): Class<*>

  /**
   * `loadClass` through CallObjectMethod ([virtual]) or CallNonvirtualObjectMethod, the protected overload when
   * [resolve]; [form] 0 is the variadic function, 1 the V one, 2 the A one, and 3 to 5 the same with ClassLoader's
   * method id for a virtual call, not that of the loader's class.
   */
  external fun loadBy(loader: ClassLoader, name: String, virtual: Boolean, resolve: Boolean, form: Int): Class<*>

  /** A nested type, so an overload's long JNI name spells its '$' as _00024. */
  interface Callback

  /** Overloads, so each is bound by its long JNI name (the argument types after "__"). */
  external fun overloaded(callback: Callback?): String

  external fun overloaded(n: Int): String

  /** U+1F600 from NewStringUTF, as the native method's last call: a jump, which leaves no return address of the library's. */
  external fun emoji(): String

  /** GetStringUTFLength of [s], as [emoji] calls it. */
  external fun utfLength(s: String): Int

  /** ThrowNew of a [type] with U+1F600 for its message, as [emoji] calls it. */
  external fun throwEmoji(type: Class<out Throwable>): Int

  /** What ThrowNew makes though its constructor is private (utffixture.c finds it by name). */
  class PrivateException private constructor(message: String) : RuntimeException(message)

  /** The app's assets under loader-fixture/ read through libandroid's AAssetManager_* and AAsset_*. */
  external fun assets(am: AssetManager): String
}
