package dev.apksim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Who a named device is and what it is made of ({@code --device galaxy-a56}, {@code pixel-10-pro-fold}...), from one
 * file, {@code dev/apksim/devices.tsv}: its system properties, which Build, SystemProperties, native code's
 * {@code __system_property_*} and {@code getprop} are all answered from, and {@code hw.*}, its figures (processors,
 * memory, battery, refresh rate). Only published or measured values are in it, each with its source; one that was
 * looked for and not found is there with no value, and the app reads what Android gives for a property that is not set
 * ("unknown" in Build).
 *
 * <p>Chosen as an app starts ({@link #launching}), so the {@code device} command and the Device Type menu change the
 * screen and not who the device is. A device with no lines in the file (phone, tablet, a WxH) has no profile, and neither
 * has a test run: tests, Compose and Espresso among them, tell apksim by Robolectric's Build.FINGERPRINT.
 *
 * <p>JDK types only, and read only for a named device: a plain launch does not open the file.
 */
public final class DeviceProfile {
  private static final String FILE = "/dev/apksim/devices.tsv";

  /** The battery of a device whose own is not known, in mAh: every way to ask gives this one number. */
  static final int BATTERY_MAH = 4000;

  /** Whose lines a device's fields come from, with how each is known: for the documentation's table and the check. */
  record Value(String value, String basis, String source) {}

  /** {@code count} processors alike; {@code implementer} is null when what they are was not found, the frequencies (kHz) 0. */
  record Cpus(int count, String implementer, String part, String variant, String revision, long minKhz, long maxKhz) {}

  private static volatile DeviceProfile current;

  final String device;
  private final Map<String, Value> values;

  private DeviceProfile(String device, Map<String, Value> values) {
    this.device = device;
    this.values = values;
  }

  /** The running app's device, or null: no named one, or a test run. */
  static DeviceProfile current() {
    return current;
  }

  /** As a launch knows its device (Main), and as an app starts, before any of its code: a standby's warm-up and each test's setup too. */
  static void launching() {
    // peek: a warm-up must not fix the device before the launch's --device is known.
    String name = Device.peek().name();
    DeviceProfile was = current;
    if (was == null || !was.device.equals(name)) current = TestActivities.testRun() ? null : of(name);
  }

  /** Lines from elsewhere than the file, by the device's name (null for one it does not have): set by what knows more devices. */
  static volatile Function<String, Map<String, Value>> others;

  /** The profile of the device of that name, or null when nothing is known of it. */
  static DeviceProfile of(String device) {
    Function<String, Map<String, Value>> more = others;
    Map<String, Value> values = more == null ? null : more.apply(device);
    if (values == null) {
      if (device.isEmpty() || Character.isDigit(device.charAt(0)) || !device.contains("-")) return null;  // phone, tablet, 411x891
      values = read().get(device);
    }
    return values == null ? null : new DeviceProfile(device, values);
  }

  /** Every device of the file with its lines, the groups' taken in. */
  static Map<String, Map<String, Value>> read() {
    Map<String, Map<String, Value>> all = new LinkedHashMap<>();
    try (InputStream in = DeviceProfile.class.getResourceAsStream(FILE)) {
      if (in == null) return all;
      BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
      for (String line; (line = r.readLine()) != null; ) {
        if (line.isEmpty() || line.charAt(0) == '#' || line.charAt(0) == '@') continue;
        String[] f = line.split("\t", -1);
        if (f.length != 5) throw new IOException("not five fields: " + line);
        Map<String, Value> of = all.computeIfAbsent(f[0], k -> new LinkedHashMap<>());
        if (f[1].equals("include")) {
          Map<String, Value> group = all.get(f[2]);
          if (group == null) throw new IOException("no group " + f[2] + " above " + f[0]);
          boolean inferred = f[3].equals("inferred");
          group.forEach((k, v) -> of.put(k, inferred && !v.value.isEmpty() ? new Value(v.value, "inferred", f[4]) : v));
        } else {
          of.put(f[1], new Value(f[2], f[3], f[4]));
        }
      }
    } catch (IOException e) {
      System.err.println("[apksim] " + FILE + ": " + e.getMessage());
    }
    all.keySet().removeIf(k -> k.startsWith("+"));
    return all;
  }

  /** The value of a key, "" when it is not published, null when the file says nothing of it. */
  String get(String key) {
    Value v = values.get(key);
    return v == null ? null : v.value;
  }

  /** The system properties, by name; "" for one a device has and nobody published. */
  Map<String, String> properties() {
    Map<String, String> out = new TreeMap<>();
    values.forEach((k, v) -> {
      if (!k.startsWith("hw.")) out.put(k, v.value);
    });
    return out;
  }

  private long number(String key, long otherwise) {
    String v = get(key);
    return v == null || v.isEmpty() ? otherwise : Long.parseLong(v);
  }

  /** The processors, in the kernel's order. */
  List<Cpus> cpus() {
    String v = get("hw.cpus");
    if (v == null || v.isEmpty()) return Collections.emptyList();
    List<Cpus> out = new ArrayList<>();
    for (String group : v.split(",")) {
      String[] f = group.split(":");
      if (f.length == 1) out.add(new Cpus(Integer.parseInt(f[0]), null, null, null, null, 0, 0));
      else out.add(new Cpus(Integer.parseInt(f[0]), f[1], f[2], f[3], f[4], Long.parseLong(f[5]), Long.parseLong(f[6])));
    }
    return out;
  }

  /** How many processors the running app's device has: the host's without a profile. */
  static int processors() {
    DeviceProfile p = current;
    int n = 0;
    if (p != null) for (Cpus c : p.cpus()) n += c.count;
    return n > 0 ? n : Runtime.getRuntime().availableProcessors();
  }

  /**
   * The processors for native code, six numbers each: implementer, part, variant and revision, as /proc/cpuinfo gives
   * them, and the least and highest frequency in kHz; an implementer of 0 when they were not found, whose cpuinfo then
   * names none. Null without a profile.
   */
  static long[] processorTable() {
    DeviceProfile p = current;
    if (p == null) return null;
    long[] out = new long[6 * processors()];
    int i = 0;
    for (Cpus c : p.cpus()) {
      for (int k = 0; k < c.count; k++, i += 6) {
        if (c.implementer == null) continue;
        out[i] = Long.decode(c.implementer);
        out[i + 1] = Long.decode(c.part);
        out[i + 2] = Long.decode(c.variant);
        out[i + 3] = Long.decode(c.revision);
        out[i + 4] = c.minKhz;
        out[i + 5] = c.maxKhz;
      }
    }
    return out;
  }

  /** What the kernel says it has, in bytes (MemTotal), or [otherwise]. */
  static long memory(long otherwise) {
    DeviceProfile p = current;
    return p == null ? otherwise : p.number("hw.mem.kb", otherwise >> 10) << 10;
  }

  /** What the device is sold with, in bytes, or [otherwise]. */
  static long advertisedMemory(long otherwise) {
    DeviceProfile p = current;
    // Without a published figure, what it is known to have rather than another device's.
    return p == null ? otherwise : p.number("hw.mem.advertised.mb", p.number("hw.mem.kb", otherwise >> 10) >> 10) << 20;
  }

  /** The battery's typical capacity in mAh, or {@link #BATTERY_MAH}. */
  static int batteryMah() {
    DeviceProfile p = current;
    return p == null ? BATTERY_MAH : (int) p.number("hw.battery.mah", BATTERY_MAH);
  }

  /** The panel's highest refresh rate that apksim's frames keep up with (--max-fps), or [otherwise]. */
  public static float refreshRate(float otherwise) {
    DeviceProfile p = current;
    return p == null ? otherwise : Math.min(p.number("hw.refresh.hz", (long) otherwise), Features.maxFps());
  }

  /** The kernel's release, as uname and os.version give it: the device's when it is published for Android 17. */
  static String kernel() {
    DeviceProfile p = current;
    String k = p == null ? null : p.get("hw.kernel");
    return k == null || k.isEmpty() ? AdbShell.KERNEL_VERSION + "-apksim" : k;
  }

  /** The panel's pixels per inch into metrics, where its size is known. */
  public static void panel(android.util.DisplayMetrics metrics) {
    double ppi = ppi();
    if (ppi > 0) metrics.xdpi = metrics.ydpi = (float) ppi;
  }

  /** The panel's pixels per inch now (a folding device's inner or cover one), or 0 when its size is not known. */
  public static double ppi() {
    DeviceProfile p = current;
    if (p == null) return 0;
    Device d = Device.peek();
    if (!d.name().equals(p.device)) return 0;  // the `device` command put the app on another screen
    Fold.Spec fold = Fold.spec(d);
    if (fold != null) return fold.ppi(Fold.state() == Fold.State.CLOSED);
    Value size = p.values.get("hw.inches");
    if (size == null || size.value.isEmpty() || size.basis.equals("assumed")) return 0;  // assumed is from the density
    Device panel = Device.named(p.device);  // whatever size the window was dragged to
    return Math.hypot(panel.widthPx(), panel.heightPx()) / Double.parseDouble(size.value);
  }

  private static volatile boolean largeHeap;

  /** Whether the running app asked for android:largeHeap, as its package was parsed. */
  static void largeHeap(boolean asked) {
    largeHeap = asked;
  }

  static boolean largeHeap() {
    return largeHeap;
  }

  /** One of ART's heap limits (dalvik.vm.heapsize...) in bytes, or [otherwise]. */
  static long heap(String key, long otherwise) {
    DeviceProfile p = current;
    String v = p == null ? null : p.get("dalvik.vm." + key);
    if (v == null || !v.endsWith("m")) return otherwise;
    return Long.parseLong(v.substring(0, v.length() - 1)) << 20;
  }
}
