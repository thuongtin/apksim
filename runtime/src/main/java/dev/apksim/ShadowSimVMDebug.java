package dev.apksim;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/**
 * dalvik.system.VMDebug's numbers about the runtime, which had no shadow: android.os.Debug.getRuntimeStat was null for
 * every name and getRuntimeStats an empty map, where a device answers a number for each, so an app's memory monitor that reads
 * the collector's counts failed at every turn. The values are the JVM's own. Its collector is another one than ART's:
 * "blocking" is the time and the number of its pauses, and what it does not count (objects, the threads' waiting) is 0,
 * as ART says before anything has happened.
 */
@Implements(className = "dalvik.system.VMDebug", isInAndroidSdk = false)
public class ShadowSimVMDebug {
  /** VMDebug.runtimeStatsMap, by its numbers (dalvik_system_VMDebug.cc, VMDebugRuntimeStatId). */
  static final String[] STATS = {"gc-count", "gc-time", "bytes-allocated", "bytes-freed", "blocking-gc-count",
      "blocking-gc-time", "gc-count-rate-histogram", "blocking-gc-count-rate-histogram", "objects-allocated",
      "total-time-waiting-for-gc", "pre-oome-gc-count"};

  @Implementation
  protected static String getRuntimeStatInternal(int id) {
    return switch (id) {
      case 0 -> Long.toString(collections(false)[0]);
      case 1 -> Long.toString(collections(false)[1]);
      case 2 -> Long.toString(allocated());
      case 3 -> Long.toString(Math.max(0, allocated() - used()));
      case 4 -> Long.toString(collections(true)[0]);
      case 5 -> Long.toString(collections(true)[1]);
      // "bucket:count,...": the empty histogram is an empty text.
      case 6, 7 -> "";
      case 8, 9, 10 -> "0";
      default -> null;
    };
  }

  @Implementation
  protected static String[] getRuntimeStatsInternal() {
    String[] all = new String[STATS.length];
    for (int i = 0; i < STATS.length; i++) all[i] = getRuntimeStatInternal(i);
    return all;
  }

  /** The calling thread's own processor time (Debug.threadCpuTimeNanos); -1 where the system cannot tell, as ART's. */
  @Implementation
  protected static long threadCpuTimeNanos() {
    var threads = ManagementFactory.getThreadMXBean();
    return threads.isCurrentThreadCpuTimeSupported() ? threads.getCurrentThreadCpuTime() : -1;
  }

  @Implementation
  protected static int getLoadedClassCount() {
    return ManagementFactory.getClassLoadingMXBean().getLoadedClassCount();
  }

  /** How many collections there were and their milliseconds. A concurrent collector has a bean for its cycles beside the
   *  one for its pauses, and only the second stops the app. */
  private static long[] collections(boolean blocking) {
    long count = 0, millis = 0;
    for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
      String name = gc.getName();
      boolean concurrent = name.contains("Cycles") || name.contains("Concurrent");
      if (blocking && concurrent) continue;
      count += Math.max(0, gc.getCollectionCount());
      millis += Math.max(0, gc.getCollectionTime());
    }
    return new long[] {count, millis};
  }

  private static long allocated() {
    return ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean t
        ? Math.max(0, t.getTotalThreadAllocatedBytes()) : used();
  }

  private static long used() {
    Runtime r = Runtime.getRuntime();
    return r.totalMemory() - r.freeMemory();
  }
}
