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
  /**
   * Past this many no more are held, and those held stay. A bound on how many, not on their bytes: each referent may be
   * of any size, so a small heap can run out here where a device would not.
   */
  private static final int MOST = 1 << 16;
  private static final long AFTER_FIRST_FRAME = 10_000_000_000L, AT_MOST = 60_000_000_000L;

  private static final class Held {
    final Object[] referents = new Object[MOST];
    final AtomicInteger next = new AtomicInteger();
  }

  /** Null outside a launch. */
  private static volatile Held held;
  private static volatile long until;

  private LaunchRefs() {}

  /**
   * An app's launch begins (in a warm launch, once the standby has its app). Not called for a test run. Called again,
   * its time starts over: a launch of a URL does, once the download that overlapped the boot is here.
   */
  public static synchronized void start() {
    until = System.nanoTime() + AT_MOST;
    held = new Held();
  }

  static void firstFrame() {
    until = Math.min(until, System.nanoTime() + AFTER_FIRST_FRAME);
  }

  /** From the host's check, every second or so. */
  static boolean tick(long now) {
    return held != null && now - until > 0 && release();
  }

  /**
   * The launch is over: from here on the references are as weak as the JVM has them. True when something was held: by
   * now it is in the old generation, which young collections do not clear, so the host owes it a full one.
   */
  static synchronized boolean release() {
    Held was = held;
    held = null;
    return was != null && was.next.get() > 0;
  }

  public static Object keep(Object referent) {
    Held to = held;
    // (Read before it is counted up, so that a full launch's counter does not run on to overflow.)
    if (to != null && referent != null && to.next.get() < MOST) {
      int i = to.next.getAndIncrement();
      if (i < MOST) to.referents[i] = referent;
    }
    return referent;
  }

  /**
   * System.gc() and Runtime.gc() of app code: what was held is let go, so that this collection clears what it would on a
   * device, and the launch holds what is referred to from here on, as on a device it still avoids collections.
   */
  public static void gc() {
    synchronized (LaunchRefs.class) {
      if (held != null) held = new Held();
    }
    System.gc();
  }
}
