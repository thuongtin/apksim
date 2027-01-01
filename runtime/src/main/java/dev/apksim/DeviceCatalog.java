package dev.apksim;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Real devices by brand and code name, for {@code --device samsung/a16} and {@code apksim devices} (DeviceSearch):
 * Google Play's catalogue, and what probes of some of them measured, as scripts/import-device-catalog.py wrote them to
 * {@code dev/apksim/catalog}. docs/internals/device-catalogue.md has the columns and the rules.
 *
 * <p>A launch reads one of the {@link #SHARDS} files, and only for a device named this way; a plain one reads none. Model
 * codes (SM-A165F) are not in the jar, because Google's list of them has no licence: {@code apksim devices update}
 * fetches it to {@code STATE/devices/models.zip}.
 *
 * <p>JDK types only: {@code apksim devices} runs on a plain JVM.
 */
final class DeviceCatalog {
  private static final String DIR = "/dev/apksim/catalog/";
  /** How the files' lines are sorted: by the code before the first tab, byte by byte, as {@link #lines} looks for one. */
  static final Comparator<String> BY_CODE = Comparator.comparing((String l) -> l.substring(0, l.indexOf('\t')).getBytes(StandardCharsets.UTF_8),
      Arrays::compareUnsigned).thenComparing(Comparator.naturalOrder());
  static final int SHARDS = 16;
  /** The Android version apksim runs. */
  static final int SDK = 37;

  /** Basis names beyond devices.tsv's: the Play catalogue says it. */
  static final String CATALOGUE = "catalogue";
  static final String PLAY = "playcatalog";
  static final String PROBE = "execubench";
  static final String MODELS = "play";
  /** An open Android build for the device sets it (LineageOS's device tree). */
  static final String CONFIGURED = "configured";
  /** Google's SDK definitions of its own devices. */
  static final String SDK_DEFINITIONS = "androidsdk";
  /** apksim's own default, because no source has the device's: a value every surface agrees on, and not a figure of the device. */
  static final String ASSUMED = "assumed";
  private static final String APKSIM = "apksim";

  record Screen(int width, int height, int dpi) {}

  /**
   * One device; lists are empty and strings "" where the catalogue says nothing. RAM is in MB of 10^6 bytes, 0 unknown.
   * {@code figures}: battery, refresh rate and panel size, where scripts/device-figures.tsv has them.
   */
  record Entry(String brand, String device, String manufacturer, String name, String form, int ramMin, int ramMax,
      String soc, String gpu, List<String> sizes, List<Integer> dpis, List<String> abis, List<Integer> sdks,
      List<String> gles, Map<String, String> measured, Map<String, DeviceFigures.Value> figures) {
    String key() {
      return brand + "/" + device;
    }

    /** Whether Play has seen it on the version apksim runs. */
    boolean onThisAndroid() {
      return sdks.contains(SDK) || measured.containsKey("ro.build.fingerprint");
    }

    /**
     * The screen a launch takes, [preset] being the preset that is this device, or null: null when the catalogue has none.
     * The density is the measured one, else the highest listed (what devices with several most often come with; the lower
     * ones are its display size setting). The size is the preset's, else the listed one with the most pixels, except that
     * a phone has none of 600 dp or more when it has another (the catalogue counts other devices' screens in a few records).
     */
    Screen screen(String preset) {
      Device same = preset == null ? null : Device.named(preset);
      // A folding device is its preset, and so is the pixel count of a phone that renders at less than its panel's.
      if (same != null && Fold.spec(same) != null) return new Screen(same.widthPx(), same.heightPx(), Math.round(same.density() * 160));
      if (sizes.isEmpty() || dpis.isEmpty()) return null;
      String measuredDpi = measured.get("hw.dpi");
      int dpi = measuredDpi != null ? Integer.parseInt(measuredDpi) : Collections.max(dpis);
      if (same != null) return new Screen(same.widthPx(), same.heightPx(), dpi);
      int w = 0, h = 0;
      boolean fits = false;
      for (String s : sizes) {
        String[] wh = s.split("x");
        int a = Integer.parseInt(wh[0]), b = Integer.parseInt(wh[1]);
        boolean phone = !form.equals("phone") || Math.min(a, b) * 160 < 600 * dpi;
        if (phone == fits ? (long) a * b > (long) w * h : phone) {
          w = a;
          h = b;
          fits = phone;
        }
      }
      // The panel of a phone with 1440 pixels across, and the density of the 1080 mode it comes in (Galaxy S25 Ultra: 1440x3120
      // and 450; at 1440 its density is 600): that mode, as the records that list both sizes have it (Galaxy S9, OnePlus 9 Pro).
      if (w == 1440 && h >= 2 * w && dpi <= 480) {
        w = 1080;
        h = h * 3 / 4;
      }
      return new Screen(w, h, dpi);
    }

    /** Why apksim cannot be this device, or null when it can. */
    String unusable(String preset) {
      switch (form) {
        case "phone", "tablet" -> {}
        case "tv" -> { return "a TV: --device tv is apksim's own"; }
        case "watch" -> { return "a watch: --device watch is apksim's own"; }
        case "car" -> { return "a car's screen: --device auto is apksim's own"; }
        case "desktop", "pc" -> { return "a computer: --device desktop is apksim's own"; }
        default -> { return "the catalogue does not say what kind of device it is"; }
      }
      if (!abis.contains("arm64-v8a")) return "no arm64-v8a: apksim loads 64-bit ARM libraries only";
      Screen s = screen(preset);
      if (s == null) return "the catalogue has no screen size for it";
      float density = s.dpi / 160f;
      if (Math.min(s.width, s.height) / density < 160 || density < 0.75f || density > 4f) {
        return "its screen is outside what apksim draws: " + s.width + "x" + s.height + " at " + s.dpi + " dpi";
      }
      return null;
    }
  }

  /** A device and the model code chosen for it, "" when it is not known. */
  record Choice(Entry entry, String model, List<String> models) {
    /** The name it is given in the running app: the key, with the model code when one was chosen by name. */
    String name(boolean chosen) {
      return chosen ? entry.key() + "/" + model : entry.key();
    }
  }

  private DeviceCatalog() {}

  // Reading.

  /** The file a device code or model code is in. The same sum in import-device-catalog.py. */
  static int shard(String code) {
    int sum = 0;
    for (byte b : code.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)) sum += b & 0xff;
    return sum % SHARDS;
  }

  static String shardName(int i) {
    return (i < 10 ? "0" : "") + i + ".tsv";
  }

  private static byte[] resource(String name) {
    try (InputStream in = DeviceCatalog.class.getResourceAsStream(DIR + name)) {
      if (in == null) throw new IllegalStateException("apksim.jar has no " + DIR + name);
      return in.readAllBytes();
    } catch (IOException e) {
      throw new IllegalStateException(DIR + name + ": " + e.getMessage());
    }
  }

  /** The lines of a file sorted by its first column in lower case whose first column is [code], in any case. */
  static List<String[]> lines(byte[] file, String code) {
    byte[] want = code.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
    int lo = 0, hi = file.length;
    while (lo < hi) {  // to the first line whose code is not below the wanted one
      int mid = lineStart(file, (lo + hi) >>> 1);
      if (compare(file, mid, want) < 0) lo = lineEnd(file, mid) + 1;
      else hi = mid;
    }
    List<String[]> out = new ArrayList<>();
    while (lo < file.length && compare(file, lo, want) == 0) {
      int end = lineEnd(file, lo);
      out.add(new String(file, lo, end - lo, StandardCharsets.UTF_8).split("\t", -1));
      lo = end + 1;
    }
    return out;
  }

  private static int lineStart(byte[] f, int at) {
    while (at > 0 && f[at - 1] != '\n') at--;
    return at;
  }

  private static int lineEnd(byte[] f, int at) {
    while (at < f.length && f[at] != '\n') at++;
    return at;
  }

  private static int compare(byte[] f, int at, byte[] want) {
    for (int i = 0; ; i++, at++) {
      int c = at < f.length && f[at] != '\t' ? f[at] & 0xff : -1;
      if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
      int w = i < want.length ? want[i] & 0xff : -1;
      if (c != w) return Integer.compare(c, w);
      if (c < 0) return 0;
    }
  }

  static Entry entry(String[] f) {
    int[] ram = {0, 0};
    if (!f[5].isEmpty()) {
      String[] r = f[5].split("-");
      ram[0] = Integer.parseInt(r[0]);
      ram[1] = Integer.parseInt(r[r.length - 1]);
    }
    Map<String, String> measured = new LinkedHashMap<>();
    if (!f[13].isEmpty()) {
      for (String kv : f[13].split("\\|")) measured.put(kv.substring(0, kv.indexOf('=')), kv.substring(kv.indexOf('=') + 1));
    }
    Map<String, DeviceFigures.Value> figures = new LinkedHashMap<>();
    if (!f[14].isEmpty()) {
      for (String kv : f[14].split("\\|")) {
        int eq = kv.indexOf('='), at = kv.lastIndexOf('@');
        String source = kv.substring(at + 1);
        put(figures, kv.substring(0, eq), kv.substring(eq + 1, at), source.equals(SDK_DEFINITIONS) ? "published" : CONFIGURED, source);
      }
    }
    return new Entry(f[1], f[0], f[2], f[3], f[4], ram[0], ram[1], f[6], f[7], list(f[8]), ints(f[9]), list(f[10]), ints(f[11]),
        list(f[12]), measured, figures);
  }

  private static List<String> list(String s) {
    return s.isEmpty() ? List.of() : Arrays.asList(s.split(","));
  }

  private static List<Integer> ints(String s) {
    if (s.isEmpty()) return List.of();
    List<Integer> out = new ArrayList<>();
    for (String n : s.split(",")) out.add(Integer.parseInt(n));
    return out;
  }

  /** The devices with that code name, in any case: one a brand. */
  static List<Entry> byDevice(String device) {
    List<Entry> out = new ArrayList<>();
    for (String[] f : lines(resource(shardName(shard(device))), device)) out.add(entry(f));
    return out;
  }

  /** Every device of one file: for `apksim devices`. */
  static List<Entry> shardEntries(int i) {
    List<Entry> out = new ArrayList<>(1700);
    for (String line : new String(resource(shardName(i)), StandardCharsets.UTF_8).split("\n")) out.add(entry(line.split("\t", -1)));
    return out;
  }

  /** Where the data is from and when: about.tsv, key to value. */
  static Map<String, String> about() {
    Map<String, String> out = new LinkedHashMap<>();
    for (String line : new String(resource("about.tsv"), StandardCharsets.UTF_8).split("\n")) {
      out.put(line.substring(0, line.indexOf('\t')), line.substring(line.indexOf('\t') + 1));
    }
    return out;
  }

  // Model codes, once `apksim devices update` has fetched them. A row is brand, marketing name, device, model.

  static File modelsFile() {
    String state = System.getProperty("apksim.state"), cache = System.getProperty("apksim.cacheRoot");  // a launch has STATE/cache
    if (state == null && cache != null) state = new File(cache).getParent();
    return state == null ? null : new File(state, "devices/models.zip");
  }

  private static byte[] models(String name) {
    File f = modelsFile();
    if (f == null || !f.isFile()) return null;
    try (ZipFile zip = new ZipFile(f)) {
      ZipEntry e = zip.getEntry(name);
      if (e == null) return null;
      try (InputStream in = zip.getInputStream(e)) {
        return in.readNBytes(32 << 20);
      }
    } catch (IOException e) {
      System.err.println("[apksim] " + f + ": " + e.getMessage() + " (apksim devices update fetches it again)");
      return null;
    }
  }

  static boolean haveModels() {
    File f = modelsFile();
    return f != null && f.isFile();
  }

  /** When the model codes were fetched (a date), or null without them. */
  static String modelsDate() {
    byte[] b = models("date");
    return b == null ? null : new String(b, StandardCharsets.UTF_8).trim();
  }

  static List<String[]> modelRowsOfShard(int i) {
    byte[] b = models("device/" + shardName(i));
    List<String[]> out = new ArrayList<>();
    if (b != null && b.length > 0) {
      for (String line : new String(b, StandardCharsets.UTF_8).split("\n")) {
        String[] f = line.split("\t", -1);
        if (f.length == 5) out.add(Arrays.copyOfRange(f, 1, 5));
      }
    }
    return out;
  }

  private static List<String[]> modelRows(String by, String code) {
    byte[] b = models(by + "/" + shardName(shard(code)));
    List<String[]> out = new ArrayList<>();
    if (b != null) for (String[] f : lines(b, code)) if (f.length == 5) out.add(Arrays.copyOfRange(f, 1, 5));
    return out;
  }

  /** A brand or device code as the catalogue spells it: Play's list has spaces and other characters where it has "_". */
  static String code(String s) {
    return s.trim().replaceAll("[^A-Za-z0-9_-]", "_");
  }

  /**
   * A device's model codes, and the one it is given when none is chosen: the measured one, or the only one under its
   * brand, or under its manufacturer's name (Google's list has some Xiaomi devices under Redmi as well); "" when there
   * are several, because which of them a buyer has is not known.
   */
  record Models(List<String> all, String usual) {}

  /** The model codes of a device from rows of its code name: those of its brand, then those of its manufacturer. */
  static Models modelsOf(Entry e, List<String[]> rows) {
    TreeSet<String> brand = new TreeSet<>(), maker = new TreeSet<>();
    for (String[] r : rows) {
      if (!code(r[2]).equals(e.device)) continue;
      if (code(r[0]).equalsIgnoreCase(e.brand)) brand.add(r[3]);
      else if (code(r[0]).equalsIgnoreCase(code(e.manufacturer))) maker.add(r[3]);
    }
    TreeSet<String> own = brand.isEmpty() ? maker : brand;
    String usual = e.measured.getOrDefault("ro.product.model", own.size() == 1 ? own.first() : "");
    LinkedHashSet<String> all = new LinkedHashSet<>(brand);
    all.addAll(maker);
    if (!usual.isEmpty()) all.add(usual);
    return new Models(new ArrayList<>(all), usual);
  }

  private static Models modelsOf(Entry e) {
    return modelsOf(e, modelRows("device", e.device));  // filed under the code as the catalogue spells it
  }

  // Choosing.

  /** The device of a name or null when it does not have the form of one: brand/device[/MODEL], a code name, a model code. */
  static Choice choose(String name) {
    Chosen was = last;  // a launch asks for its screen, its profile and its note
    if (was == null || !was.name.equals(name)) last = was = new Chosen(name, find(name));
    return was.choice;
  }

  private record Chosen(String name, Choice choice) {}

  private static volatile Chosen last;

  private static Choice find(String name) {
    String[] part = name.split("/", 3);
    if (part.length == 1) {
      if (part[0].isBlank()) return null;
      List<Entry> of = byDevice(part[0]);
      if (of.size() == 1) return choice(of.get(0), null);
      if (of.size() > 1) throw new IllegalArgumentException("several devices have the code name " + name + ": " + keys(of));
      return byModel(name);
    }
    List<Entry> alike = new ArrayList<>();
    for (Entry e : byDevice(part[1])) {
      if (e.brand.equals(part[0]) && e.device.equals(part[1])) return choice(e, part.length == 3 ? part[2] : null);
      if (e.brand.equalsIgnoreCase(part[0])) alike.add(e);
    }
    if (alike.size() > 1) throw new IllegalArgumentException("several devices are called " + name + " but for upper and lower case: " + keys(alike));
    return alike.isEmpty() ? null : choice(alike.get(0), part.length == 3 ? part[2] : null);
  }

  private static Choice choice(Entry e, String model) {
    Models known = modelsOf(e);
    List<String> models = known.all;
    if (model != null) {
      for (String m : models) if (m.equalsIgnoreCase(model)) return new Choice(e, m, models);
      throw new IllegalArgumentException(models.isEmpty() || !haveModels()
          ? "the model codes of " + e.key() + " are not on this Mac: `apksim devices update` fetches Google's list"
          : e.key() + " has no model code " + model + ": " + String.join(", ", models));
    }
    return new Choice(e, known.usual, models);
  }

  private static Choice byModel(String model) {
    List<String> keys = new ArrayList<>();
    Choice found = null;
    boolean named = false;
    for (String[] r : modelRows("model", model)) {
      named = true;
      for (Entry e : byDevice(code(r[2]))) {
        List<String> models = modelsOf(e).all;
        if (!models.contains(r[3]) || keys.contains(e.key() + "/" + r[3])) continue;
        keys.add(e.key() + "/" + r[3]);
        found = new Choice(e, r[3], models);
      }
    }
    if (keys.size() > 1) throw new IllegalArgumentException("several devices have the model code " + model + ": " + String.join(", ", keys));
    if (found == null && named) throw new IllegalArgumentException("the catalogue has no specifications of the device with the model code " + model);
    return found;
  }

  private static String keys(List<Entry> of) {
    StringBuilder sb = new StringBuilder();
    for (Entry e : of) sb.append(sb.length() > 0 ? ", " : "").append(e.key()).append(e.name.isEmpty() ? "" : " (" + e.name + ")");
    return sb.toString();
  }

  /** What --device NAME runs on: null when no device is called that; a message when several are, or it cannot be run. */
  static Device device(String name) {
    Choice c = choose(name);
    if (c == null) return null;
    Entry e = c.entry;
    String preset = preset(e), why = unusable(c, preset);
    if (why != null) throw new IllegalArgumentException("apksim cannot be " + e.key() + (e.name.isEmpty() ? "" : " (" + e.name + ")") + ": " + why);
    if (preset != null && Fold.spec(preset) != null) return Device.named(preset);
    Screen s = e.screen(preset);
    float density = s.dpi / 160f;
    DeviceFigures.others = n -> n.contains("/") ? profile(n) : null;  // who it is; a preset's lines stay devices.tsv's
    return new Device(c.name(chosen(c)), e.form, Math.round(s.width / density), Math.round(s.height / density), density, s.width, s.height);
  }

  /**
   * Why apksim cannot be this device with this model code, or null when it can. A folding device is run as its preset, whose
   * values are one model's: another model's would be a mix, so it is refused.
   */
  static String unusable(Choice c, String preset) {
    if (preset != null && Fold.spec(preset) != null && !c.model.isEmpty()) {
      String of = DeviceFigures.read().get(preset).get("ro.product.model").value();
      if (!c.model.equals(of)) return "a folding device is run as the preset " + preset + ", which is the model " + of + " and not " + c.model;
    }
    return c.entry.unusable(preset);
  }

  /** The preset that is this device (galaxy-a56 for samsung/a56x), or null. */
  static String preset(Entry e) {
    return presets().get(e.key());
  }

  /** Whether the model code is not the one the key alone means, and so stays in the name. */
  static boolean chosen(Choice c) {
    return !c.model.isEmpty() && !c.model.equals(modelsOf(c.entry).usual);
  }

  /** The preset a folding device is run as, because the catalogue does not know both its displays, or null. */
  static String foldingPreset(Entry e) {
    String preset = preset(e);
    return preset != null && Fold.spec(preset) != null ? preset : null;
  }

  /** brand/device of the devices.tsv presets, to their names. */
  static Map<String, String> presets() {
    Map<String, String> out = new LinkedHashMap<>();
    DeviceFigures.read().forEach((name, v) -> {
      if (v.containsKey("ro.product.brand") && v.containsKey("ro.product.device")) {
        out.put(v.get("ro.product.brand").value() + "/" + v.get("ro.product.device").value(), name);
      }
    });
    return out;
  }

  // The profile.

  /** Of a build, and so only known for a device measured on this Android; the rest of these are of the one device. */
  private static final String[] UNPUBLISHED = {"ro.product.model", "ro.product.name", "ro.product.board", "ro.hardware",
      "ro.board.platform", "ro.soc.manufacturer", "ro.soc.model", "ro.product.first_api_level", "ro.build.id",
      "ro.build.display.id", "ro.build.version.incremental", "ro.build.fingerprint", "ro.build.date.utc", "ro.build.user",
      "ro.build.host", "ro.bootloader", "hw.kernel"};

  /** What a measured device's other model code does not share with it: the product and the build are the code's own. */
  private static final String[] OF_THE_MODEL = {"ro.product.name", "ro.build.id", "ro.build.display.id",
      "ro.build.version.incremental", "ro.build.version.security_patch", "ro.build.fingerprint", "ro.build.date.utc",
      "ro.build.user", "ro.build.host", "ro.bootloader", "hw.kernel"};

  /** The profile's lines for a device of the catalogue, as devices.tsv has them for a preset; null when there is none. */
  static Map<String, DeviceFigures.Value> profile(String name) {
    Choice c = choose(name);
    return c == null ? null : profile(c);
  }

  static Map<String, DeviceFigures.Value> profile(Choice c) {
    Entry e = c.entry;
    Map<String, DeviceFigures.Value> out = new LinkedHashMap<>();
    for (String k : UNPUBLISHED) put(out, k, "", "unpublished", PLAY);
    put(out, "ro.product.brand", e.brand, CATALOGUE, PLAY);
    put(out, "ro.product.device", e.device, CATALOGUE, PLAY);
    put(out, "ro.product.manufacturer", e.manufacturer, CATALOGUE, PLAY);
    // Samsung names its phones and tablets after what they are sold as, not after the model code (devices.tsv @samsung-name).
    if (e.brand.equals("samsung") && e.name.startsWith("Galaxy ") && (e.form.equals("phone") || e.form.equals("tablet"))) put(out, "hw.name", e.name, "inferred", PLAY);
    // The low end: MemTotal of the smallest version, which devices of the same name have at least.
    if (e.ramMin > 0) put(out, "hw.mem.kb", String.valueOf(e.ramMin * 1000000L >> 10), CATALOGUE, PLAY);
    for (String[] f : groups()) if (inGroup(e, f)) put(out, f[2], f[3], "inferred", PROBE);
    assumed(e, out);
    out.putAll(e.figures);
    // What the maker says of a device that is also a preset, whichever of its models it is.
    String preset = preset(e);
    if (preset != null) {
      Map<String, DeviceFigures.Value> p = DeviceFigures.read().get(preset);
      for (String k : new String[] {"hw.battery.mah", "hw.refresh.hz", "hw.inches", "hw.mem.advertised.mb"}) if (p.containsKey(k)) out.put(k, p.get(k));
    }
    e.measured.forEach((k, v) -> {
      if (!k.equals("hw.dpi") && !k.equals("hw.android")) put(out, k, v, "measured", PROBE);
    });
    String measured = e.measured.get("ro.product.model");
    if (!c.model.equals(measured == null ? "" : measured)) {
      if (measured != null) for (String k : OF_THE_MODEL) if (out.containsKey(k)) put(out, k, "", "unpublished", PROBE);
      put(out, "ro.product.model", c.model, "published", MODELS);
    }
    return out;
  }

  /**
   * What an app is told of the battery and the panel where nobody's figure was found: one value for all such devices, so that
   * every way to ask gives the same, and marked as no figure of the device's. The panel is as large as its density says,
   * so its pixels per inch are the density's own.
   */
  private static void assumed(Entry e, Map<String, DeviceFigures.Value> out) {
    put(out, "hw.battery.mah", String.valueOf(DeviceFigures.BATTERY_MAH), ASSUMED, APKSIM);
    put(out, "hw.refresh.hz", "60", ASSUMED, APKSIM);
    Screen s = e.screen(preset(e));
    if (s != null) put(out, "hw.inches", String.format(Locale.ROOT, "%.2f", Math.hypot(s.width, s.height) / s.dpi), ASSUMED, APKSIM);
  }

  /** groups.tsv: soc, brand or all; which one; a key; its value; how many measured devices have it. */
  static List<String[]> groups() {
    List<String[]> out = new ArrayList<>();
    for (String line : new String(resource("groups.tsv"), StandardCharsets.UTF_8).split("\n")) out.add(line.split("\t", -1));
    return out;
  }

  /**
   * Whether a line of groups.tsv is about a device. The maker's name is spelled as the maker's own brand has it ("samsung",
   * and "Xiaomi" for Redmi), so an HTC-made Nexus stays HTC's; the device's brand decides where the catalogue names no maker.
   */
  static boolean inGroup(Entry e, String[] group) {
    return switch (group[0]) {
      case "soc" -> !e.soc.isEmpty() && group[1].equals(e.soc);
      case "brand" -> group[2].equals("ro.product.manufacturer") && !e.manufacturer.isEmpty()
          ? group[1].equalsIgnoreCase(e.manufacturer) : group[1].equals(e.brand);
      default -> true;
    };
  }

  private static void put(Map<String, DeviceFigures.Value> out, String k, String v, String basis, String source) {
    out.put(k, new DeviceFigures.Value(v, basis, source));
  }

  /** What a launch says of a device it only partly knows, or null. */
  static String note(String name) {
    Choice c = choose(name);
    if (c == null) return null;
    List<String> say = new ArrayList<>();
    if (c.model.isEmpty()) {
      say.add(c.models.isEmpty()
          ? "its model code is not known here, so Build.MODEL is \"unknown\"" + (haveModels() ? "" : " (`apksim devices update` fetches Google's list)")
          : "it has several model codes, so Build.MODEL is \"unknown\": --device " + c.entry.key() + "/" + c.models.get(0)
              + " chooses one of " + String.join(", ", c.models));
    }
    if (!c.entry.onThisAndroid()) say.add("Google Play's catalogue does not have it on Android 17, which it is shown with here");
    return say.isEmpty() ? null : "[apksim] device " + c.entry.key() + (c.entry.name.isEmpty() ? "" : " (" + c.entry.name + ")") + ": " + String.join("; ", say);
  }
}
