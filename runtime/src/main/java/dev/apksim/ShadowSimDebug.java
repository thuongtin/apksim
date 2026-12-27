package dev.apksim;

import android.os.Debug;
import java.util.HashMap;
import java.util.Map;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowDebug;

/**
 * Native-heap size counters on {@link Debug}. Robolectric's {@link ShadowDebug} shadows
 * {@link Debug#getNativeHeapAllocatedSize()} with the JVM's used heap ({@code totalMemory() - freeMemory()}), leaving
 * {@link Debug#getNativeHeapSize()} and {@link Debug#getNativeHeapFreeSize()} as unshadowed natives returning 0 (so
 * callers computing utilization divide by zero or observe allocated &gt; size). Answer all three from {@link Runtime}
 * so they stay coherent, non-negative, and zero-cost on both macOS and Linux.
 */
@Implements(Debug.class)
public class ShadowSimDebug extends ShadowDebug {
  @Implementation
  protected static long getNativeHeapSize() {
    return Runtime.getRuntime().totalMemory();
  }

  @Implementation
  protected static long getNativeHeapAllocatedSize() {
    Runtime runtime = Runtime.getRuntime();
    return Math.max(0L, runtime.totalMemory() - runtime.freeMemory());
  }

  @Implementation
  protected static long getNativeHeapFreeSize() {
    return Runtime.getRuntime().freeMemory();
  }

  /** Robolectric's shadow answers this with an empty map; the values are {@link ShadowSimVMDebug}'s. */
  @Implementation
  protected static Map<String, String> getRuntimeStats() {
    Map<String, String> all = new HashMap<>();
    for (int i = 0; i < ShadowSimVMDebug.STATS.length; i++) {
      all.put("art.gc." + ShadowSimVMDebug.STATS[i], ShadowSimVMDebug.getRuntimeStatInternal(i));
    }
    return all;
  }
}
