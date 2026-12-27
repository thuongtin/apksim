package dev.apksim;

import android.os.Handler;
import android.os.Looper;

/**
 * The Java side of the NDK's ALooper for loaded ELF code (native/alooper.c, issue 477). On a device a thread's Java
 * Looper and its native ALooper are one object, so fd callbacks a library adds with ALooper_addFd on the main thread
 * (or a HandlerThread) run there while the Java Looper loops. Here the native side's watcher thread polls those fds and,
 * when one is ready, {@link #post}s an asynchronous message (as a device's native events are not held by sync barriers)
 * that runs the ready callbacks on that thread through {@link #pump}. Called from native code, but for {@link #made}.
 */
public final class NativeLoopers {
  private NativeLoopers() {}

  /** Set by alooper_init: before it no library is loaded, so no thread has an ALooper. */
  private static volatile boolean ready;

  /**
   * The calling thread's Java Looper has been made (its constructor, patched by scripts/relocate-libs.java
   * patchShadowPausedLooper, calls this). An ALooper the thread prepared before is the same looper from here on, as on a
   * device: Lynx's engine adds a timerfd to one, then calls Looper.prepare() and loop(), and runs its tasks from that fd.
   */
  public static void made(Looper looper) {
    if (ready) adopt(looper);
  }

  /** The calling thread's Java Looper, or null. */
  static Object myLooper() {
    return Looper.myLooper();
  }

  /** False when the looper has quit. */
  static boolean post(Object looper, long nativeLooper, int token) {
    boolean posted = Handler.createAsync((Looper) looper).post(() -> pump(nativeLooper, token));
    // Host's loop would run the main thread's at its next frame line while anything animates; a device's looper runs a
    // ready fd's callback at once. Flutter's engine runs its tasks through a timerfd here, three or four for a frame.
    if (posted && looper == Looper.getMainLooper()) Host.wake();
    return posted;
  }

  /**
   * Whether a Java looper's AChoreographer has its vsyncs from Host's loop, which then calls {@link #frame} at the next
   * one if it is wanted [now]. Else its frames are the native side's own work.
   */
  static boolean postFrame(Object looper, long choreographer, boolean now) {
    return looper == Looper.getMainLooper() && NativeVsync.post(choreographer, now);
  }

  /** The next vsync's System.nanoTime(), for a looper that waits for it itself. */
  static long nextVsync() {
    return NativeVsync.next();
  }

  /** The time between two frames in nanoseconds. */
  static long framePeriod() {
    return 1_000_000_000L / NativeVsync.hz();
  }

  /** The same by the display's refresh rate, whatever cap frames are drawn under. */
  static long displayPeriod() {
    return 1_000_000_000L / Features.displayHz();
  }

  /** The time between two vsyncs of {@link #nextVsync}, in nanoseconds. */
  static long vsyncStep() {
    return NativeVsync.step();
  }

  /** Runs the main thread's native frame callbacks, for the vsync at [nanoTime] of System.nanoTime(); as pump. */
  static native void frame(long choreographer, long nanoTime);

  /** Backs the ALooper this thread has, if any, with its Java Looper; registered by alooper_init. */
  private static native void adopt(Object looper);

  /** Runs the callbacks of the ready fds on this (the looper's) thread; registered by alooper_init. */
  private static native void pump(long nativeLooper, int token);
}
