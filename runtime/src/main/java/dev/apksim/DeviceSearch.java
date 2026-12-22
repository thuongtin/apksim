package dev.apksim;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * {@code apksim devices}: finds the real devices --device knows (the presets of devices.tsv and DeviceCatalog's), says
 * what is known of one and from where, and fetches Google's list of model codes. On a plain JVM with only apksim.jar,
 * like {@code apksim skin}. The JSON is for other programs: docs/internals/device-catalogue.md has it, and
 * a change that takes a field away or gives it another meaning raises {@link #FORMAT}.
 */
public final class DeviceSearch {
  static final int FORMAT = 1;
  private static final String LIST = "https://storage.googleapis.com/play_public/supported_devices.csv";
  /** The list was 4.9 MB and 55,155 rows in December 2026. */
  private static final int MAX_LIST = 64 << 20, MIN_ROWS = 20000;
  private static final String USAGE = """
      usage: apksim devices [search] [TEXT...] [--brand B] [--form phone|tablet|foldable|tv|watch|car|desktop|pc|unknown]
                            [--sdk N] [--abi ABI] [--data preset|measured|catalogue|name] [--runnable]
                            [--limit N] [--offset N] [--json]
             apksim devices show DEVICE [--json]     what is known of one device, and where each value is from
             apksim devices stats [--json]           how many there are, and how much is known of them
             apksim devices update [--from FILE]     fetch Google's list of model codes (SM-A166B)
      TEXT is any part of a maker, name, code name or model code. A device is then run with --device BRAND/DEVICE,
      or BRAND/DEVICE/MODEL for one of its model codes.""";

  /** A reason to stop, printed as "apksim devices: MESSAGE" and the exit status. */
  private static final class Fail extends Exception {
    final int status;

    Fail(String message, int status) {
      super(message);
      this.status = status;
    }
  }

  /**
   * One line of a search. {@code data} is how much is known: preset (the maker's own pages), measured (read from a
   * retail device), catalogue (Google Play's), name (only the names and codes of Google's list: it cannot be run).
   */
  private record Row(String key, String data, String brand, String manufacturer, String name, String device,
      List<String> models, String form, String reason, DeviceCatalog.Entry entry, String preset, DeviceCatalog.Screen screen,
      int ramMin, int ramMax, boolean fingerprint) {
    boolean runnable() {
      return reason == null;
    }

    Row because(String why) {
      return new Row(key, data, brand, manufacturer, name, device, models, form, why, entry, preset, screen, ramMin, ramMax, fingerprint);
    }

    Row on(DeviceCatalog.Screen s) {
      return new Row(key, data, brand, manufacturer, name, device, models, form, reason, entry, preset, s, ramMin, ramMax, fingerprint);
    }

    /** What a search looks in, in lower case. */
    String text() {
      return (brand + "\n" + manufacturer + "\n" + name + "\n" + device + "\n" + key + "\n" + String.join("\n", models)).toLowerCase(Locale.ROOT);
    }
  }

  private DeviceSearch() {}

  public static void main(String[] args) {
    try {
      System.out.println(run(List.of(args)));
    } catch (Fail f) {
      System.err.println(f.getMessage().startsWith("usage") ? f.getMessage() : "apksim devices: " + f.getMessage());
      System.exit(f.status);
    } catch (IOException | IllegalArgumentException e) {
      System.err.println("apksim devices: " + e.getMessage());
      System.exit(1);
    } catch (InterruptedException e) {
      System.exit(130);
    }
  }

  private static String run(List<String> args) throws Fail, IOException, InterruptedException {
    String verb = args.isEmpty() ? "search" : args.get(0);
    return switch (verb) {
      case "help", "--help", "-h" -> USAGE;
      case "show" -> show(args.subList(1, args.size()));
      case "stats" -> stats(args.subList(1, args.size()));
      case "update" -> update(args.subList(1, args.size()));
      case "search" -> search(args.isEmpty() ? args : args.subList(1, args.size()));
      default -> search(args);
    };
  }

  // Searching.

  private static String search(List<String> args) throws Fail {
    List<String> words = new ArrayList<>();
    String brand = null, form = null, abi = null, data = null;
    int sdk = 0, limit = 50, offset = 0;
    boolean runnable = false, json = false;
    for (int i = 0; i < args.size(); i++) {
      String a = args.get(i);
      switch (a) {
        case "--brand" -> brand = value(args, ++i);
        case "--form" -> form = oneOf(args, ++i, "phone", "tablet", "foldable", "tv", "watch", "car", "desktop", "pc", "unknown");
        case "--abi" -> abi = value(args, ++i);
        case "--data" -> data = oneOf(args, ++i, "preset", "measured", "catalogue", "name");
        case "--sdk" -> sdk = number(args, ++i);
        case "--limit" -> limit = number(args, ++i);
        case "--offset" -> offset = number(args, ++i);
        case "--runnable" -> runnable = true;
        case "--json" -> json = true;
        default -> {
          if (a.startsWith("-")) throw new Fail("no such option: " + a + "\n" + USAGE, 2);
          for (String w : a.toLowerCase(Locale.ROOT).split("\\s+")) if (!w.isEmpty()) words.add(w);
        }
      }
    }
    String b = brand, f = form, ab = abi, d = data;
    int s = sdk;
    boolean run = runnable;
    Predicate<Row> wanted = r -> (b == null || r.brand.equalsIgnoreCase(b) || r.manufacturer.equalsIgnoreCase(b))
        && (f == null || r.form.equals(f)) && (d == null || r.data.equals(d)) && (!run || r.runnable())
        && (ab == null || r.entry != null && r.entry.abis().contains(ab)) && (s == 0 || r.entry != null && r.entry.sdks().contains(s));
    String all = String.join(" ", words);
    Map<Row, Integer> found = new LinkedHashMap<>();
    for (Row r : rows()) {
      if (!wanted.test(r)) continue;
      String text = r.text();
      if (words.stream().allMatch(text::contains)) found.put(r, rank(r, words, all));
    }
    List<Row> sorted = new ArrayList<>(found.keySet());
    sorted.sort(Comparator.comparing((Row r) -> !r.data.equals("preset")).thenComparing(found::get)
        .thenComparing(r -> !r.runnable()).thenComparing(r -> !r.data.equals("measured"))
        .thenComparing(r -> r.entry == null || r.entry.sdks().isEmpty() ? 0 : -Collections.max(r.entry.sdks()))
        .thenComparing(Row::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Row::key));
    int from = Math.min(offset, sorted.size());
    List<Row> page = sorted.subList(from, limit == 0 ? sorted.size() : (int) Math.min(sorted.size(), (long) from + limit));
    if (json) {
      JsonOut o = new JsonOut(1 << 16).obj().kv("format", FORMAT).kv("catalogue", DeviceCatalog.about().get("catalogue.date"))
          .kv("models", DeviceCatalog.modelsDate()).kv("total", sorted.size()).kv("offset", from).key("devices").arr();
      for (Row r : page) json(o.obj(), r).endObj();
      return o.endArr().endObj().b.toString();
    }
    StringBuilder out = new StringBuilder();
    for (Row r : page) {
      out.append(String.format("%-34s %-34s %-9s %-11s %s%n", r.key, clip(r.name, 34), r.data,
          r.screen == null ? "" : r.screen.width() + "x" + r.screen.height(),
          r.reason == null ? clip(String.join(", ", r.models), 60) : "not runnable: " + r.reason));
    }
    out.append(sorted.size()).append(sorted.size() == 1 ? " device" : " devices");
    if (page.size() < sorted.size()) out.append(", ").append(from + 1).append('-').append(from + page.size()).append(" shown (--limit 0 for all)");
    if (!DeviceCatalog.haveModels()) out.append("\nmodel codes (SM-A166B) are found after `apksim devices update` has fetched Google's list");
    return out.toString();
  }

  /** 0 a code or the whole name, 1 a name that starts with it, 2 the words somewhere. */
  private static int rank(Row r, List<String> words, String all) {
    if (words.isEmpty()) return 2;
    if (r.device.equalsIgnoreCase(all) || r.key.equalsIgnoreCase(all) || r.name.equalsIgnoreCase(all)
        || r.models.stream().anyMatch(all::equalsIgnoreCase)) return 0;
    String name = r.name.toLowerCase(Locale.ROOT);
    return name.startsWith(all) || (r.brand + " " + name).toLowerCase(Locale.ROOT).startsWith(all) ? 1 : 2;
  }

  private static String clip(String s, int n) {
    return s.length() <= n ? s : s.substring(0, n - 3) + "...";
  }

  /** Every device: the presets, the catalogue, and what Google's list has besides. */
  private static List<Row> rows() {
    List<Row> out = new ArrayList<>();
    Map<String, String> presets = DeviceCatalog.presets();
    Map<String, Map<String, DeviceProfile.Value>> profiles = DeviceProfile.read();
    List<Row> catalogue = new ArrayList<>(26000);
    for (int i = 0; i < DeviceCatalog.SHARDS; i++) {
      Map<String, List<String[]>> codes = new HashMap<>();
      for (String[] r : DeviceCatalog.modelRowsOfShard(i)) codes.computeIfAbsent(DeviceCatalog.code(r[2]), k -> new ArrayList<>()).add(r);
      Set<String[]> taken = new HashSet<>();  // by identity: an array has no equals
      for (DeviceCatalog.Entry e : DeviceCatalog.shardEntries(i)) {
        List<String[]> of = codes.getOrDefault(e.device(), List.of());
        List<String> models = DeviceCatalog.modelsOf(e, of).all();
        for (String[] r : of) if (models.contains(r[3])) taken.add(r);
        catalogue.add(row(e, models, presets.get(e.key())));
      }
      Map<String, List<String[]>> rest = new TreeMap<>();
      codes.values().forEach(rs -> rs.forEach(r -> {
        if (!taken.contains(r) && !r[2].isBlank()) rest.computeIfAbsent(r[0] + "/" + r[2], k -> new ArrayList<>()).add(r);
      }));
      rest.forEach((key, rs) -> {
        TreeSet<String> names = new TreeSet<>(), models = new TreeSet<>();
        for (String[] r : rs) {
          if (!r[1].isBlank()) names.add(r[1]);
          models.add(r[3]);
        }
        catalogue.add(new Row(key, "name", rs.get(0)[0], "", String.join(", ", names), rs.get(0)[2], new ArrayList<>(models), "unknown",
            "Google's list has its names and codes only, no screen or processor", null, null, null, 0, 0, false));
      });
    }
    Map<String, Row> byKey = new HashMap<>();
    for (Row r : catalogue) byKey.put(r.key, r);
    presets.forEach((key, name) -> out.add(preset(name, profiles.get(name), byKey.get(key))));
    out.addAll(catalogue);
    return out;
  }

  private static Row row(DeviceCatalog.Entry e, List<String> models, String preset) {
    return new Row(e.key(), e.measured().isEmpty() ? "catalogue" : "measured", e.brand(), e.manufacturer(), e.name(), e.device(), models, e.form(),
        e.unusable(preset), e, preset, e.screen(preset), e.ramMin(), e.ramMax(), e.measured().containsKey("ro.build.fingerprint"));
  }

  private static Row preset(String name, Map<String, DeviceProfile.Value> profile, Row same) {
    Device d = Device.named(name);
    String model = text(profile, "ro.product.model"), mb = text(profile, "hw.mem.advertised.mb");
    int ram = mb.isEmpty() ? 0 : Integer.parseInt(mb);
    return new Row(name, "preset", text(profile, "ro.product.brand"), text(profile, "ro.product.manufacturer"),
        same == null || same.name.isEmpty() ? name : same.name, text(profile, "ro.product.device"), model.isEmpty() ? List.of() : List.of(model),
        d.kind(), null, same == null ? null : same.entry, name, new DeviceCatalog.Screen(d.widthPx(), d.heightPx(), Math.round(d.density() * 160)),
        ram, ram, !text(profile, "ro.build.fingerprint").isEmpty());
  }

  /** Whether the battery, the rate or the size is the device's own, and not assumed. */
  private static boolean figure(Row r, String key) {
    return r.entry.figures().containsKey(key) || r.preset != null && !text(DeviceProfile.read().get(r.preset), key).isEmpty();
  }

  private static String text(Map<String, DeviceProfile.Value> profile, String key) {
    DeviceProfile.Value v = profile.get(key);
    return v == null ? "" : v.value();
  }

  /** The members of one device's object, in every command's JSON. Unknown strings are null, unknown lists empty. */
  private static JsonOut json(JsonOut o, Row r) {
    DeviceCatalog.Entry e = r.entry;
    o.kv("key", r.key).kv("brand", r.brand).kv("manufacturer", known(r.manufacturer)).kv("name", known(r.name)).kv("codename", r.device);
    strings(o, "models", r.models);
    o.kv("form", r.form).kv("runnable", r.runnable()).kv("reason", r.reason).kv("data", r.data).key("screen");
    if (r.screen == null) o.str(null);
    else o.obj().kv("width", r.screen.width()).kv("height", r.screen.height()).kv("dpi", r.screen.dpi()).endObj();
    o.key("ram");
    if (r.ramMax == 0) o.str(null);
    else o.obj().kv("minMb", r.ramMin).kv("maxMb", r.ramMax).endObj();
    o.kv("soc", e == null ? null : known(e.soc())).kv("gpu", e == null ? null : known(e.gpu()));
    strings(o, "abis", e == null ? List.of() : e.abis());
    o.key("sdks").arr();
    if (e != null) for (int n : e.sdks()) o.num(n);
    return o.endArr().kv("android17", r.fingerprint || e != null && e.onThisAndroid() ? "reported" : "assumed")
        .kv("fingerprint", r.fingerprint).kv("preset", r.preset);
  }

  private static String known(String s) {
    return s.isEmpty() ? null : s;
  }

  private static void strings(JsonOut o, String key, List<String> of) {
    o.key(key).arr();
    for (String s : of) o.str(s);
    o.endArr();
  }

  // One device.

  private static String show(List<String> args) throws Fail {
    boolean json = args.contains("--json");
    List<String> names = args.stream().filter(a -> !a.equals("--json")).toList();
    if (names.size() != 1 || names.get(0).startsWith("--")) throw new Fail(USAGE, 2);
    String name = names.get(0);
    Map<String, DeviceProfile.Value> profile = DeviceProfile.read().get(name);
    Row row;
    String run = name;  // what --device takes for exactly this, model code and all
    if (profile != null) {
      String key = text(profile, "ro.product.brand") + "/" + text(profile, "ro.product.device");
      DeviceCatalog.Choice same = DeviceCatalog.choose(key);
      row = preset(name, profile, same == null ? null : row(same.entry(), same.models(), name));
    } else {
      DeviceCatalog.Choice c = DeviceCatalog.choose(name);
      if (c == null) {  // a search also finds what only Google's list has
        row = rows().stream().filter(r -> r.entry == null && r.key.equalsIgnoreCase(name)).findFirst()
            .orElseThrow(() -> new Fail("no device is called " + name + ": apksim devices search " + name, 1));
        profile = Map.of();
      } else {
        String preset = DeviceCatalog.preset(c.entry()), why = DeviceCatalog.unusable(c, preset);
        row = row(c.entry(), c.models(), preset).because(why);
        run = c.name(DeviceCatalog.chosen(c));
        profile = why == null && DeviceCatalog.foldingPreset(c.entry()) != null ? DeviceProfile.read().get(preset) : DeviceCatalog.profile(c);
        if (why == null) {  // the screen as a launch gets it
          Device d = DeviceCatalog.device(name);
          row = row.on(new DeviceCatalog.Screen(d.widthPx(), d.heightPx(), Math.round(d.density() * 160)));
        }
      }
    }
    Map<String, String> sources = sources();
    if (json) {
      JsonOut o = json(new JsonOut(1 << 13).obj().kv("format", FORMAT).kv("device", run), row);
      strings(o, "screens", row.entry == null ? List.of() : row.entry.sizes());
      o.key("densities").arr();
      if (row.entry != null) for (int n : row.entry.dpis()) o.num(n);
      o.endArr();
      strings(o, "gles", row.entry == null ? List.of() : row.entry.gles());
      o.key("fields").arr();
      profile.forEach((k, v) -> o.obj().kv("key", k).kv("value", known(v.value())).kv("basis", v.basis()).kv("source", v.source()).endObj());
      o.endArr().key("sources").obj();
      profile.values().stream().map(DeviceProfile.Value::source).distinct().filter(sources::containsKey).forEach(s -> o.kv(s, sources.get(s)));
      return o.endObj().endObj().b.toString();
    }
    StringBuilder out = new StringBuilder();
    line(out, "device", row.key + (row.name.isEmpty() ? "" : "  (" + row.name + ")"));
    line(out, "run it", row.reason == null ? "apksim --device " + (run.contains(" ") ? "'" + run + "'" : run) + " APP.apk" : "not runnable: " + row.reason);
    line(out, "model codes", row.models.isEmpty() ? "not known" + (DeviceCatalog.haveModels() ? "" : " (apksim devices update)") : String.join(", ", row.models));
    if (row.screen != null) line(out, "screen", row.screen.width() + "x" + row.screen.height() + " at " + row.screen.dpi() + " dpi");
    DeviceCatalog.Entry e = row.entry;
    if (e != null) {
      line(out, "catalogue", "screens " + String.join(", ", e.sizes()) + "; dpi " + join(e.dpis()) + "; RAM " + (e.ramMax() == 0 ? "not known"
          : e.ramMin() == e.ramMax() ? e.ramMin() + " MB" : e.ramMin() + "-" + e.ramMax() + " MB"));
      line(out, "", e.soc() + "; " + e.gpu() + "; " + String.join(", ", e.abis()) + "; Android SDK " + join(e.sdks()));
      if (!row.fingerprint && !e.onThisAndroid()) line(out, "", "not seen on Android 17, which apksim runs: that is assumed");
    }
    line(out, "the app is told", "");
    profile.forEach((k, v) -> out.append(String.format("  %-34s %s  [%s]%n", k, v.value().isEmpty() ? "-" : v.value(),
        v.basis().equals(DeviceCatalog.ASSUMED) ? "assumed: not a figure of this device" : v.basis() + ", " + v.source())));
    line(out, "sources", "");
    profile.values().stream().map(DeviceProfile.Value::source).distinct().filter(sources::containsKey)
        .forEach(s -> out.append(String.format("  %-34s %s%n", s, sources.get(s))));
    return out.toString().stripTrailing();
  }

  private static void line(StringBuilder out, String what, String value) {
    out.append(String.format("%-16s%s", what, value).stripTrailing()).append('\n');
  }

  private static String join(List<Integer> n) {
    return String.join(", ", n.stream().map(String::valueOf).toList());
  }

  /** What each source name of a field stands for: devices.tsv's "@" lines. */
  private static Map<String, String> sources() {
    Map<String, String> out = new HashMap<>();
    try (InputStream in = DeviceSearch.class.getResourceAsStream("/dev/apksim/devices.tsv")) {
      for (String l : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
        if (l.startsWith("@")) out.put(l.substring(1, l.indexOf('\t')), l.substring(l.indexOf('\t') + 1));
      }
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return out;
  }

  // Counting.

  private static String stats(List<String> args) throws Fail {
    boolean json = args.equals(List.of("--json"));
    if (!json && !args.isEmpty()) throw new Fail(USAGE, 2);
    List<Row> rows = rows();
    Map<String, Integer> data = new LinkedHashMap<>(), forms = new TreeMap<>(), fields = new LinkedHashMap<>();
    Map<String, Integer> brands = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    for (String d : new String[] {"preset", "measured", "catalogue", "name"}) data.put(d, 0);
    String[] names = {"name", "screen", "ram", "soc", "gpu", "abis", "sdks", "gles", "model code", "one model code", "seen on Android 17",
        "processors", "heap limits", "board and hardware", "fingerprint", "processors, with the chip's", "heap limits, with the brand's",
        "battery", "refresh rate", "panel size"};
    for (String n : names) fields.put(n, 0);
    int runnable = 0, catalogue = 0;
    List<String[]> cpus = new ArrayList<>(), heaps = new ArrayList<>();
    for (String[] g : DeviceCatalog.groups()) {
      if (g[2].equals("hw.cpus")) cpus.add(g);
      if (g[2].equals("dalvik.vm.heapsize")) heaps.add(g);
    }
    for (Row r : rows) {
      data.merge(r.data, 1, Integer::sum);
      if (r.data.equals("preset")) continue;  // each is one of the catalogue's too
      brands.merge(r.brand.isEmpty() ? "(none)" : r.brand, 1, Integer::sum);
      if (r.entry == null) continue;
      catalogue++;
      if (r.runnable()) runnable++;
      forms.merge(r.form, 1, Integer::sum);
      DeviceCatalog.Entry e = r.entry;
      boolean[] has = {!r.name.isEmpty(), r.screen != null, r.ramMax > 0, !e.soc().isEmpty(), !e.gpu().isEmpty(), !e.abis().isEmpty(),
          !e.sdks().isEmpty(), !e.gles().isEmpty(), !r.models.isEmpty(), r.models.size() == 1, e.onThisAndroid(), e.measured().containsKey("hw.cpus"),
          e.measured().containsKey("dalvik.vm.heapsize"), e.measured().containsKey("ro.hardware"), r.fingerprint,
          e.measured().containsKey("hw.cpus") || cpus.stream().anyMatch(g -> DeviceCatalog.inGroup(e, g)),
          e.measured().containsKey("dalvik.vm.heapsize") || heaps.stream().anyMatch(g -> DeviceCatalog.inGroup(e, g)),
          figure(r, "hw.battery.mah"), figure(r, "hw.refresh.hz"), figure(r, "hw.inches")};
      for (int i = 0; i < has.length; i++) if (has[i]) fields.merge(names[i], 1, Integer::sum);
    }
    Map<String, String> about = DeviceCatalog.about();
    if (json) {
      JsonOut o = new JsonOut(1 << 15).obj().kv("format", FORMAT).kv("catalogue", about.get("catalogue.date"))
          .kv("models", DeviceCatalog.modelsDate()).kv("devices", catalogue).kv("runnable", runnable);
      counts(o, "data", data);
      counts(o, "forms", forms);
      counts(o, "fields", fields);
      o.key("brands").arr();
      brands.forEach((b, n) -> o.obj().kv("brand", b).kv("devices", n).endObj());
      o.endArr().key("about").obj();
      about.forEach(o::kv);
      return o.endObj().endObj().b.toString();
    }
    StringBuilder out = new StringBuilder();
    line(out, "devices", catalogue + " in Google Play's catalogue of " + about.get("catalogue.date") + ", " + runnable + " runnable");
    line(out, "how known", data.get("preset") + " presets; " + data.get("measured") + " measured, " + data.get("catalogue") + " from the catalogue, "
        + data.get("name") + " more by name only, outside the catalogue");
    line(out, "model codes", DeviceCatalog.haveModels() ? "Google's list, fetched " + DeviceCatalog.modelsDate() : "not fetched (apksim devices update)");
    line(out, "kinds", "");
    forms.forEach((k, n) -> out.append(String.format("  %-22s %6d%n", k, n)));
    line(out, "known of", "");
    int total = catalogue;
    fields.forEach((k, n) -> out.append(String.format(Locale.ROOT, "  %-30s %6d  %5.1f%%%n", k, n, 100.0 * n / total)));
    return out.append(brands.size()).append(" brands (--json lists them)").toString();
  }

  private static void counts(JsonOut o, String key, Map<String, Integer> of) {
    o.key(key).obj();
    of.forEach(o::kv);
    o.endObj();
  }

  // Model codes.

  private static String update(List<String> args) throws Fail, IOException, InterruptedException {
    if (!args.isEmpty() && !(args.size() == 2 && args.get(0).equals("--from"))) throw new Fail(USAGE, 2);
    File to = DeviceCatalog.modelsFile();
    if (to == null) throw new Fail("run it as `apksim devices update`", 1);
    byte[] csv = args.isEmpty() ? fetch() : Files.readAllBytes(Path.of(args.get(1)));
    List<String[]> rows = parse(csv);
    write(to.toPath(), rows, LocalDate.now().toString());
    return rows.size() + " model codes, in " + to;
  }

  private static byte[] fetch() throws Fail, IOException, InterruptedException {
    HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NEVER).build();
    HttpRequest get = HttpRequest.newBuilder(URI.create(LIST)).timeout(Duration.ofMinutes(2)).header("User-Agent", "apksim/1").build();
    HttpResponse<InputStream> r = http.send(get, HttpResponse.BodyHandlers.ofInputStream());
    try (InputStream in = r.body()) {
      if (r.statusCode() != 200) throw new Fail(LIST + " answered " + r.statusCode(), 1);
      byte[] b = in.readNBytes(MAX_LIST + 1);
      if (b.length > MAX_LIST) throw new Fail(LIST + " is over " + (MAX_LIST >> 20) + " MB: not what it was", 1);
      return b;
    }
  }

  /** Google's list: UTF-16 CSV of brand, marketing name, device, model. Refused when it is not that, or far shorter than it was. */
  static List<String[]> parse(byte[] csv) throws IOException {
    boolean wide = csv.length > 1 && ((csv[0] == -1 && csv[1] == -2) || (csv[0] == -2 && csv[1] == -1));
    String text = new String(csv, wide ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8);
    List<String[]> rows = new ArrayList<>();
    List<String> row = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean quoted = false;
    for (int i = 0, n = text.length(); i <= n; i++) {
      char c = i < n ? text.charAt(i) : '\n';
      if (quoted && i < n) {
        if (c != '"') field.append(c == '\t' || c == '\n' || c == '\r' ? ' ' : c);
        else if (i + 1 < n && text.charAt(i + 1) == '"') field.append(text.charAt(i++));
        else quoted = false;
      } else if (c == '"') {
        quoted = true;
      } else if (c == ',' || c == '\n') {
        row.add(field.toString().trim());
        field.setLength(0);
        if (c == '\n') {
          if (row.size() == 4) rows.add(row.toArray(new String[0]));
          else if (row.size() != 1 || !row.get(0).isEmpty()) throw new IOException("not Google's list of devices: a line of " + row.size() + " fields");
          row.clear();
        }
      } else if (c != '\r') {
        field.append(c == '\t' ? ' ' : c);
      }
    }
    if (rows.isEmpty() || !String.join(",", rows.get(0)).equals("Retail Branding,Marketing Name,Device,Model")) {
      throw new IOException("not Google's list of devices: its first line is not the one expected");
    }
    rows.remove(0);
    if (rows.size() < MIN_ROWS) throw new IOException("Google's list of devices has only " + rows.size() + " lines: not taken");
    return rows;
  }

  /** The list as DeviceCatalog reads it: by device and by model code, in the catalogue's shards, each sorted by its code. */
  static void write(Path to, List<String[]> rows, String date) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      entry(zip, "date", date + "\n");
      for (String by : new String[] {"device", "model"}) {
        List<TreeSet<String>> shards = new ArrayList<>();
        for (int i = 0; i < DeviceCatalog.SHARDS; i++) shards.add(new TreeSet<>(DeviceCatalog.BY_CODE));
        for (String[] r : rows) {
          String code = by.equals("device") ? DeviceCatalog.code(r[2]) : r[3];
          if (!code.isEmpty()) shards.get(DeviceCatalog.shard(code)).add(code.toLowerCase(Locale.ROOT) + "\t" + String.join("\t", r));
        }
        for (int i = 0; i < shards.size(); i++) entry(zip, by + "/" + DeviceCatalog.shardName(i), String.join("\n", shards.get(i)) + "\n");
      }
    }
    Files.createDirectories(to.getParent());
    Path part = Files.createTempFile(to.getParent(), "models", ".part");
    try {
      Files.write(part, bytes.toByteArray());
      Files.move(part, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(part);
    }
  }

  private static void entry(ZipOutputStream zip, String name, String text) throws IOException {
    zip.putNextEntry(new ZipEntry(name));
    zip.write(text.getBytes(StandardCharsets.UTF_8));
    zip.closeEntry();
  }

  // Options.

  private static String value(List<String> args, int i) throws Fail {
    if (i >= args.size()) throw new Fail(args.get(i - 1) + " needs a value", 2);
    return args.get(i);
  }

  private static int number(List<String> args, int i) throws Fail {
    String v = value(args, i);
    if (!v.matches("[0-9]{1,8}")) throw new Fail(args.get(i - 1) + " needs a number, not " + v, 2);
    return Integer.parseInt(v);
  }

  private static String oneOf(List<String> args, int i, String... of) throws Fail {
    String v = value(args, i);
    if (!List.of(of).contains(v)) throw new Fail(args.get(i - 1) + " is one of " + String.join(", ", of) + ", not " + v, 2);
    return v;
  }
}
