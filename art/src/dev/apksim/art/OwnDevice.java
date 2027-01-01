package dev.apksim.art;

import dev.apksim.ArtManifest;
import dev.apksim.DeviceTable;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who the simulated device is and what it is made of: apksim's own one of the launch's kind, from the default engine's
 * {@code devices.tsv}. Build, the system properties, adb's answers, /proc and the memory and processor calls all read it
 * here, so that they agree, and none of them has the host's.
 */
final class OwnDevice {
  /** What a test run reads for its fingerprint: tests tell this engine by it, as they tell the default one by Robolectric's. */
  static final String TEST_FINGERPRINT = "apksim/standalone/generic:17/ART/1:user/test-keys";

  /** What uname and os.version say. */
  static final String KERNEL = "6.6.0-android15";

  private static final int LARGE_HEAP = 0x100000;  // ApplicationInfo.FLAG_LARGE_HEAP
  private static final Map<String, Map<String, String>> KINDS = new ConcurrentHashMap<>();

  private OwnDevice() {}

  /** Its lines, as the launch chose them: the {@code device} command changes the screen and not who the device is. */
  static Map<String, String> of(Vm vm) {
    return vm.framework.context.device;
  }

  static Map<String, String> lines(String kind) {
    return KINDS.computeIfAbsent(kind, k -> Map.copyOf(DeviceTable.own(k)));
  }

  /** The system properties; "" for one that is the device's and not known, which Build reads as "unknown". */
  static Map<String, String> properties(Map<String, String> device, boolean test) {
    Map<String, String> out = new HashMap<>(device);
    out.keySet().removeIf(k -> k.startsWith("hw."));
    for (String k : new String[] {"release", "release_or_codename", "release_or_preview_display"}) out.put("ro.build.version." + k, "17");
    out.put("ro.build.version.preview_sdk", "0");
    if (test) out.put("ro.build.fingerprint", TEST_FINGERPRINT);
    return out;
  }

  static int processors(Vm vm) {
    return Integer.parseInt(of(vm).get("hw.cpus"));
  }

  /** What the kernel says there is, in kB. */
  static long memoryKb(Vm vm) {
    return Long.parseLong(of(vm).get("hw.mem.kb"));
  }

  /** What the device is sold with, in MB. */
  static long advertisedMb(Vm vm) {
    return Long.parseLong(of(vm).get("hw.mem.advertised.mb"));
  }

  /** /proc/cpuinfo: what the processors can do, and not whose they are, which nothing says. A test run has a Cortex-A76's lines, as it always had. */
  static String cpuinfo(Vm vm) {
    boolean part = DeviceIdentity.testRun(vm);
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < processors(vm); i++)
      out.append("processor\t: ").append(i)
          .append("\nBogoMIPS\t: 38.40\nFeatures\t: fp asimd aes pmull sha1 sha2 crc32 atomics\n")
          .append(part ? "CPU implementer\t: 0x41\nCPU architecture: 8\nCPU variant\t: 0x1\nCPU part\t: 0xd0b\nCPU revision\t: 0\n\n"
              : "CPU architecture: 8\n\n");
    return out.toString();
  }

  /** Runtime's three, as the default engine's AppRuntime has them: the limit an app of this device gets, and not this process's. */
  static long maxMemory(Vm vm) {
    ArtManifest manifest = vm.framework.manifest;
    return heap(vm, manifest != null && (manifest.appFlags() & LARGE_HEAP) != 0 ? "heapsize" : "heapgrowthlimit");
  }

  static long totalMemory(Vm vm) { return total(vm, used(vm)); }

  static long freeMemory(Vm vm) {
    long used = used(vm);
    return total(vm, used) - used;
  }

  private static long used(Vm vm) {
    Runtime r = Runtime.getRuntime();
    return Math.min(r.totalMemory() - r.freeMemory(), maxMemory(vm) / 4 * 3);
  }

  private static long total(Vm vm, long used) {
    return Math.min(maxMemory(vm), Math.max(heap(vm, "heapstartsize"), used + heap(vm, "heapmaxfree")));
  }

  /** One of the heap's limits (dalvik.vm.heapsize...) in bytes. */
  static long heap(Vm vm, String key) {
    String v = of(vm).get("dalvik.vm." + key);
    return Long.parseLong(v.substring(0, v.length() - 1)) << 20;
  }
}
