package dev.apksim;

/**
 * {@link Runtime}'s figures as app code reads them (MethodTranslator): the processors and the heap of the device the app
 * runs on, where the host's 24 GB heap told an app to make caches no phone has room for, and gave away the Mac. Only a
 * device with a profile has figures to give ({@link DeviceProfile}); elsewhere, and in test runs, they are the JVM's.
 * The heap itself is no smaller: an app that needs more than the device allows gets it, and reads at most three
 * quarters of the limit as used, so it does not take itself for one about to run out.
 */
public final class AppRuntime {
  private AppRuntime() {}

  public static int availableProcessors(Runtime r) {
    return DeviceProfile.current() == null ? r.availableProcessors() : DeviceProfile.processors();
  }

  public static long maxMemory(Runtime r) {
    long own = r.maxMemory();
    if (DeviceProfile.current() == null) return own;
    return DeviceProfile.heap(DeviceProfile.largeHeap() ? "heapsize" : "heapgrowthlimit", own);
  }

  public static long totalMemory(Runtime r) {
    return DeviceProfile.current() == null ? r.totalMemory() : total(r, used(r));
  }

  public static long freeMemory(Runtime r) {
    if (DeviceProfile.current() == null) return r.freeMemory();
    long used = used(r);
    return total(r, used) - used;
  }

  private static long used(Runtime r) {
    return Math.min(r.totalMemory() - r.freeMemory(), maxMemory(r) / 4 * 3);
  }

  /** ART's heap grows from heapstartsize and keeps at most heapmaxfree unused after a collection. */
  private static long total(Runtime r, long used) {
    return Math.min(maxMemory(r), Math.max(DeviceProfile.heap("heapstartsize", 0), used + DeviceProfile.heap("heapmaxfree", 0)));
  }
}
