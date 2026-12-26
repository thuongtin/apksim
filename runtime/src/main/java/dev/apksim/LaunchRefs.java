package dev.apksim;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * What an app's own weak references point to stays alive while the app launches, as it does on a device: ART raises the
 * heap's limit after the fork "to avoid GC during app launch" (art/runtime/gc/heap.cc, PostForkChildAction), where this
 * JVM's small young generation is collected dozens of times. An app that registers an object only through a
 * WeakReference and looks it up a moment later found it gone here (docs/internals/translator-and-caches.md).
 *
 * <p>MethodTranslator sends each referent of app code through {@link #keep}, and the app's own calls for a collection
 * to {@link #gc}, which lets go first, so that one clears what it would on a device.
 */
public final class LaunchRefs {
  /** Past this many the launch holds no more: a bound on the memory, never reached by the apps measured. */
  private static final int MOST = 1 << 16;
  private static final long AFTER_FIRST_FRAME = 10_000_000_000L, AT_MOST = 60_000_000_000L;

  private static final AtomicInteger next = new AtomicInteger();
  private static volatile Object[] held;
  private static volatile long until;

  private LaunchRefs() {}

  /** The app's launch begins (in a warm launch, once the standby has its app). */
  public static void start() {
    next.set(0);
    until = System.nanoTime() + AT_MOST;
    held = new Object[MOST];
  }

  static void firstFrame() {
    until = Math.min(until, System.nanoTime() + AFTER_FIRST_FRAME);
  }

  /** From the host's check, every second or so. */
  static void tick(long now) {
    if (held != null && now - until > 0) release();
  }

  /** The launch is over: from here on the references are as weak as the JVM has them. */
  static void release() {
    held = null;
  }

  public static Object keep(Object referent) {
    Object[] to = held;
    if (to != null && referent != null) {
      int i = next.getAndIncrement();
      if (i >= 0 && i < MOST) to[i] = referent;
      else release();
    }
    return referent;
  }

  /** System.gc() and Runtime.gc() of app code. */
  public static void gc() {
    release();
    System.gc();
  }
}
