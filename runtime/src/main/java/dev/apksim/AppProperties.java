package dev.apksim;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.Charset;
import java.util.AbstractCollection;
import java.util.AbstractSet;
import java.util.Collection;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * What {@link System#getProperty} and {@link System#getProperties} answer app code: ART's values, not HotSpot's.
 * Libraries find out where they run from these: JNA's {@code Platform.isAndroid()} wants an {@code os.name} starting
 * with "Linux" and a {@code java.vm.name} of "Dalvik", OkHttp the latter, and a large chat app picks the class its
 * native code is built for by whether {@code java.specification.vendor} has "android" in it (without it a handle stayed
 * 0, and the library crashed). With the host's they look for desktop libraries and paths.
 *
 * <p>The values are AOSP's: {@code java.lang.AndroidHardcodedSystemProperties}, {@code sun.misc.Version} and
 * {@code System.initUnchangeableSystemProperties} in libcore. Only translated code calls here, and of it not Mockito,
 * Byte Buddy, Objenesis and MockK (MethodTranslator), which work on HotSpot's classes; apksim and Robolectric read the
 * host's own. Calls by reflection and through JNI still reach the host's {@code System} directly.
 *
 * <p>The engine's {@code robolectric.*} switches are hidden from app code outside test runs, including through
 * {@code System.getProperties()}, while staying untouched in the host's {@code System} properties so Robolectric and
 * the JDK keep their own behavior. Fixed ART properties ({@code os.name}, {@code java.vm.name}, ...) cannot be mutated
 * or cleared on the host JVM by app code.
 */
public final class AppProperties {
  private AppProperties() {}

  /** Those only a desktop JVM has: null on Android, unless the app set one itself. */
  private static final Set<String> DESKTOP = Set.of("java.vendor.version", "java.vendor.url.bug",
      "java.version.date", "java.vm.info", "java.vm.compressedOopsMode", "java.specification.maintenance.version", "jdk.debug",
      "native.encoding", "stdout.encoding", "stderr.encoding", "stdin.encoding", "sun.jnu.encoding", "sun.arch.data.model",
      "sun.boot.library.path", "sun.cpu.endian", "sun.io.unicode.encoding", "sun.java.command", "sun.java.launcher",
      "sun.management.compiler", "apple.awt.application.name");

  /** ART's unchangeable properties: libcore's PropertiesWithNonOverrideableDefaults ignores writes and clears. */
  private static final List<String> FIXED_KEYS = List.of(
      "os.name", "os.arch", "os.version",
      "java.vm.name", "java.vm.version",
      "java.vendor", "java.vm.vendor", "java.specification.vendor", "java.vm.specification.vendor",
      "java.vendor.url", "java.vm.vendor.url",
      "java.specification.name", "java.vm.specification.name",
      "java.specification.version", "java.vm.specification.version", "java.runtime.version",
      "java.runtime.name", "java.version", "java.class.version",
      "java.compiler", "java.ext.dirs", "java.home", "java.class.path",
      "user.name");

  private static final Set<String> FIXED_KEY_SET = Set.copyOf(FIXED_KEYS);

  /** Sentinel marking a shadowed or host-protected key that app code explicitly cleared. */
  private static final Object CLEARED = new Object();

  /** Private identity token to detect {@code new Properties(System.getProperties())} without reflection. */
  private static final String VIEW_PROBE = new String("dev.apksim.AppProperties.VIEW_PROBE");

  /** App-side values for shadowed keys (robolectric.*, DESKTOP, user.home, user.dir) and cleared host-protected keys. */
  private static final ConcurrentHashMap<String, Object> appOverrides = new ConcurrentHashMap<>();

  /** Live filtered view returned by {@link #getProperties()} outside test runs. */
  private static final AppPropertiesView VIEW = new AppPropertiesView();

  /** Snapshot of ordinary writable properties before app code runs, used by {@link #setProperties(Properties)} on null. */
  private static volatile Map<Object, Object> initialOrdinary = captureOrdinary();

  public static String getProperty(String key) {
    checkKey(key);
    String fixed = fixedProperty(key);
    if (fixed != null) return fixed;
    if (isShadowed(key)) {
      Object v = appOverrides.get(key);
      if (v == CLEARED) return null;
      if (v != null) return v instanceof String s ? s : null;
      return defaultShadowed(key);
    }
    if ("http.agent".equals(key)) {
      String v = System.getProperty(key);
      return v != null ? v : userAgent();
    }
    if (appOverrides.get(key) == CLEARED) return null;
    return System.getProperty(key);
  }

  public static String getProperty(String key, String def) {
    String v = getProperty(key);
    return v != null ? v : def;
  }

  public static String setProperty(String key, String value) {
    checkKey(key);
    Objects.requireNonNull(value);
    Object prev = putObject(key, value);
    return prev instanceof String s ? s : null;
  }

  public static String clearProperty(String key) {
    checkKey(key);
    Object prev = removeObject(key);
    return prev instanceof String s ? s : null;
  }

  public static Properties getProperties() {
    // Instrumentation tests under --instrument read System.getProperties() to check host os.name and apksim.*.
    return TestActivities.testRun() ? System.getProperties() : VIEW;
  }

  public static void setProperties(Properties props) {
    if (TestActivities.testRun()) {
      System.setProperties(props);
      return;
    }
    if (props == VIEW) return;
    synchronized (VIEW) {
      if (props == null) {
        appOverrides.clear();
        Map<Object, Object> initial = initialOrdinary;
        for (Object key : new java.util.ArrayList<>(System.getProperties().keySet())) {
          if (key instanceof String s && (FIXED_KEY_SET.contains(s) || isShadowed(s) || isHostProtected(s))) continue;
          if (!initial.containsKey(key)) System.getProperties().remove(key);
        }
        for (Map.Entry<Object, Object> e : initial.entrySet()) {
          System.getProperties().put(e.getKey(), e.getValue());
        }
        return;
      }
      Map<Object, Object> incoming = new LinkedHashMap<>();
      // If props was created with new Properties(System.getProperties()), JDK's stringPropertyNames() reads
      // defaults.map directly (which is empty on VIEW), so seed incoming from VIEW's live snapshot first.
      if (props.getProperty(VIEW_PROBE) == VIEW_PROBE) {
        incoming.putAll(VIEW.snapshot());
      }
      for (String name : props.stringPropertyNames()) {
        String value = props.getProperty(name);
        if (value != null) incoming.put(name, value);
      }
      for (Map.Entry<Object, Object> e : props.entrySet()) {
        incoming.put(e.getKey(), e.getValue());
      }
      for (Object key : VIEW.snapshot().keySet()) {
        if (!incoming.containsKey(key)) VIEW.remove(key);
      }
      for (Map.Entry<Object, Object> e : incoming.entrySet()) {
        if (e.getKey() != null && e.getValue() != null) VIEW.put(e.getKey(), e.getValue());
      }
    }
  }

  public static boolean getBoolean(String key) {
    return Boolean.parseBoolean(named(key));
  }

  public static Integer getInteger(String key) {
    return getInteger(key, null);
  }

  public static Integer getInteger(String key, int def) {
    Integer value = getInteger(key, null);
    return value != null ? value : Integer.valueOf(def);
  }

  public static Integer getInteger(String key, Integer def) {
    String value = named(key);
    if (value != null) {
      try {
        return Integer.decode(value);
      } catch (NumberFormatException e) {
        return def;
      }
    }
    return def;
  }

  public static Long getLong(String key) {
    return getLong(key, null);
  }

  public static Long getLong(String key, long def) {
    Long value = getLong(key, null);
    return value != null ? value : Long.valueOf(def);
  }

  public static Long getLong(String key, Long def) {
    String value = named(key);
    if (value != null) {
      try {
        return Long.decode(value);
      } catch (NumberFormatException e) {
        return def;
      }
    }
    return def;
  }

  /** A null or empty name is no property to these, not an error. */
  private static String named(String key) {
    return key == null || key.isEmpty() ? null : getProperty(key);
  }

  private static void checkKey(String key) {
    if (key == null) throw new NullPointerException("key can't be null");
    if (key.isEmpty()) throw new IllegalArgumentException("key can't be empty");
  }

  private static Object getObject(String key) {
    String fixed = fixedProperty(key);
    if (fixed != null) return fixed;
    if (isShadowed(key)) {
      Object v = appOverrides.get(key);
      if (v == CLEARED) return null;
      return v != null ? v : defaultShadowed(key);
    }
    if ("http.agent".equals(key)) {
      Object v = System.getProperties().get(key);
      return v != null ? v : userAgent();
    }
    if (appOverrides.get(key) == CLEARED) return null;
    return System.getProperties().get(key);
  }

  private static Object putObject(String key, Object value) {
    synchronized (VIEW) {
      String fixed = fixedProperty(key);
      if (fixed != null) return fixed;  // Never overwrite host os.name, java.vm.name, etc.
      if (isShadowed(key)) {
        Object prev = appOverrides.put(key, value);
        if (prev == CLEARED) return null;
        return prev != null ? prev : defaultShadowed(key);
      }
      if ("http.agent".equals(key)) {
        Object prev = System.getProperties().put(key, value);
        return prev != null ? prev : userAgent();
      }
      boolean wasCleared = appOverrides.remove(key, CLEARED);
      Object prev = System.getProperties().put(key, value);
      return wasCleared ? null : prev;
    }
  }

  private static Object removeObject(String key) {
    synchronized (VIEW) {
      String fixed = fixedProperty(key);
      if (fixed != null) return fixed;  // Never clear host os.name, java.vm.name, etc.
      if (isShadowed(key)) {
        String def = defaultShadowed(key);
        if (def != null) {
          Object prev = appOverrides.put(key, CLEARED);
          if (prev == CLEARED) return null;
          return prev != null ? prev : def;
        }
        Object prev = appOverrides.remove(key);
        return prev == CLEARED ? null : prev;
      }
      if ("http.agent".equals(key)) {
        Object prev = System.getProperties().remove(key);
        return prev != null ? prev : userAgent();
      }
      if (isHostProtected(key)) {
        Object prev = appOverrides.put(key, CLEARED);
        return prev == CLEARED ? null : System.getProperties().get(key);
      }
      return System.getProperties().remove(key);
    }
  }

  private static String fixedProperty(String key) {
    return switch (key) {
      case "os.name" -> "Linux";
      case "os.arch" -> "x86_64".equals(HostOs.apkAbi()) ? "x86_64" : "aarch64";
      case "os.version" -> DeviceFigures.kernel();
      case "java.vm.name" -> "Dalvik";
      case "java.vm.version" -> "2.1.0";
      case "java.vendor", "java.vm.vendor", "java.specification.vendor", "java.vm.specification.vendor" -> "The Android Project";
      case "java.vendor.url", "java.vm.vendor.url" -> "http://www.android.com/";
      case "java.specification.name" -> "Dalvik Core Library";
      case "java.vm.specification.name" -> "Dalvik Virtual Machine Specification";
      case "java.specification.version", "java.vm.specification.version", "java.runtime.version" -> "0.9";
      case "java.runtime.name" -> "Android Runtime";
      case "java.version" -> "0";
      case "java.class.version" -> "50.0";
      case "java.compiler", "java.ext.dirs" -> "";
      case "java.home" -> "/apex/com.android.art";
      case "java.class.path" -> ".";
      case "user.name" -> userName();
      default -> null;
    };
  }

  private static boolean isShadowed(String key) {
    return engines(key) || DESKTOP.contains(key) || "user.home".equals(key) || "user.dir".equals(key);
  }

  private static String defaultShadowed(String key) {
    if ("user.home".equals(key)) return "";
    if ("user.dir".equals(key)) return "/";
    return null;
  }

  /** Host keys apksim reads at runtime: hiding them from app code must never remove them from System. */
  private static boolean isHostProtected(String key) {
    return key.startsWith("apksim.");
  }

  /** One that the engine under the app reads: no device has it. A test run sees them, as it did. */
  private static boolean engines(String key) {
    return key.startsWith("robolectric.") && !TestActivities.testRun();
  }

  /** The host's values of user.home and user.name, captured before app code runs. */
  private static volatile Map<String, String> hosts = hosts();

  private static Map<String, String> hosts() {
    Map<String, String> out = new java.util.HashMap<>();
    out.put("user.home", System.getProperty("user.home"));
    out.put("user.dir", System.getProperty("user.dir"));
    out.put("user.name", System.getProperty("user.name"));
    return out;
  }

  private static Map<Object, Object> captureOrdinary() {
    Map<Object, Object> out = new LinkedHashMap<>();
    for (Map.Entry<Object, Object> e : System.getProperties().entrySet()) {
      Object k = e.getKey();
      Object v = e.getValue();
      if (k == null || v == null) continue;
      if (k instanceof String s && (FIXED_KEY_SET.contains(s) || isShadowed(s) || isHostProtected(s))) continue;
      out.put(k, v);
    }
    return out;
  }

  /** Before any app code (Main): clear previous launch overrides and refresh host values for a standby. */
  static void beforeApp() {
    synchronized (VIEW) {
      appOverrides.clear();
      hosts = hosts();
      initialOrdinary = captureOrdinary();
    }
  }

  /** Sets one of the engine's after the app has started, which is not the app setting it. */
  static synchronized void setEngines(String key, String value) {
    System.setProperty(key, value);
  }

  /** The computer's own user.home or user.name, whatever the app has set since. */
  static String hostProperty(String key) {
    return hosts.get(key);
  }

  /** getpwuid's name for the app's uid: user 0's 124th app is u0_a123. */
  private static String userName() {
    try {
      int uid = android.os.Process.myUid();
      int app = uid % 100000;
      return app >= 10000 && app < 20000 ? "u" + uid / 100000 + "_a" + (app - 10000) : "u0_a0";
    } catch (LinkageError | RuntimeException e) {
      return "u0_a0";
    }
  }

  /** As RuntimeInit.getDefaultUserAgent makes it (of RELEASE_OR_CODENAME, which Robolectric's build.prop lacks). */
  private static String userAgent() {
    try {
      StringBuilder s = new StringBuilder("Dalvik/2.1.0 (Linux; U; Android ").append(android.os.Build.VERSION.RELEASE);
      if ("REL".equals(android.os.Build.VERSION.CODENAME) && !android.os.Build.MODEL.isEmpty()) s.append("; ").append(android.os.Build.MODEL);
      if (!android.os.Build.ID.isEmpty()) s.append(" Build/").append(android.os.Build.ID);
      return s.append(')').toString();
    } catch (LinkageError | RuntimeException e) {
      return "Dalvik/2.1.0 (Linux; U; Android)";
    }
  }

  /**
   * Live filtered view of {@link System#getProperties()} for app code: reads filter out engine/desktop keys and apply
   * ART values, while writes route through {@link AppProperties} so normal keys reach {@code System} and fixed/engine
   * keys never corrupt the host JVM.
   */
  private static final class AppPropertiesView extends Properties {
    Properties snapshot() {
      Properties snap = new Properties();
      for (Map.Entry<Object, Object> e : System.getProperties().entrySet()) {
        Object k = e.getKey();
        Object v = e.getValue();
        if (k == null || v == null) continue;
        if (k instanceof String s) {
          if (fixedProperty(s) != null || isShadowed(s)) continue;
          if (appOverrides.get(s) == CLEARED) continue;
        }
        snap.put(k, v);
      }
      for (String k : FIXED_KEYS) {
        String v = fixedProperty(k);
        if (v != null) snap.put(k, v);
      }
      if (!snap.containsKey("http.agent")) snap.put("http.agent", userAgent());
      Object home = getObject("user.home");
      if (home != null) snap.put("user.home", home);
      Object dir = getObject("user.dir");
      if (dir != null) snap.put("user.dir", dir);
      for (Map.Entry<String, Object> e : appOverrides.entrySet()) {
        Object v = e.getValue();
        if (v != CLEARED) snap.put(e.getKey(), v);
      }
      return snap;
    }

    @Override
    public String getProperty(String key) {
      if (key == VIEW_PROBE) return VIEW_PROBE;
      Object v = get(key);
      return v instanceof String s ? s : null;
    }

    @Override
    public String getProperty(String key, String defaultValue) {
      String v = getProperty(key);
      return v != null ? v : defaultValue;
    }

    @Override
    public synchronized Object setProperty(String key, String value) {
      return put(key, value);
    }

    @Override
    public Object get(Object key) {
      Objects.requireNonNull(key);
      if (key instanceof String s) return getObject(s);
      return System.getProperties().get(key);
    }

    @Override
    public Object getOrDefault(Object key, Object defaultValue) {
      Object v = get(key);
      return v != null ? v : defaultValue;
    }

    @Override
    public boolean containsKey(Object key) {
      return get(key) != null;
    }

    @Override
    public boolean contains(Object value) {
      return snapshot().contains(value);
    }

    @Override
    public boolean containsValue(Object value) {
      return snapshot().containsValue(value);
    }

    @Override
    public synchronized Object put(Object key, Object value) {
      Objects.requireNonNull(key);
      Objects.requireNonNull(value);
      if (key instanceof String s) return putObject(s, value);
      return System.getProperties().put(key, value);
    }

    @Override
    public synchronized Object remove(Object key) {
      Objects.requireNonNull(key);
      if (key instanceof String s) return removeObject(s);
      return System.getProperties().remove(key);
    }

    @Override
    public synchronized void putAll(Map<?, ?> t) {
      for (Map.Entry<?, ?> e : t.entrySet()) put(e.getKey(), e.getValue());
    }

    @Override
    public synchronized void clear() {
      for (Object k : snapshot().keySet()) remove(k);
    }

    @Override
    public int size() {
      return snapshot().size();
    }

    @Override
    public boolean isEmpty() {
      return snapshot().isEmpty();
    }

    @Override
    public Enumeration<Object> keys() {
      return snapshot().keys();
    }

    @Override
    public Enumeration<Object> elements() {
      return snapshot().elements();
    }

    @Override
    public Enumeration<?> propertyNames() {
      return snapshot().propertyNames();
    }

    @Override
    public Set<String> stringPropertyNames() {
      return snapshot().stringPropertyNames();
    }

    @Override
    public Set<Object> keySet() {
      return new AbstractSet<>() {
        @Override public Iterator<Object> iterator() {
          Iterator<Object> it = snapshot().keySet().iterator();
          return new Iterator<>() {
            private Object last;
            @Override public boolean hasNext() { return it.hasNext(); }
            @Override public Object next() { return last = it.next(); }
            @Override public void remove() {
              if (last == null) throw new IllegalStateException();
              AppPropertiesView.this.remove(last);
              last = null;
            }
          };
        }
        @Override public int size() { return AppPropertiesView.this.size(); }
        @Override public boolean contains(Object o) { return AppPropertiesView.this.containsKey(o); }
        @Override public boolean remove(Object o) { return o != null && AppPropertiesView.this.remove(o) != null; }
        @Override public void clear() { AppPropertiesView.this.clear(); }
      };
    }

    @Override
    public Collection<Object> values() {
      return new AbstractCollection<>() {
        @Override public Iterator<Object> iterator() {
          Iterator<Map.Entry<Object, Object>> it = snapshot().entrySet().iterator();
          return new Iterator<>() {
            private Object lastKey;
            @Override public boolean hasNext() { return it.hasNext(); }
            @Override public Object next() {
              Map.Entry<Object, Object> e = it.next();
              lastKey = e.getKey();
              return e.getValue();
            }
            @Override public void remove() {
              if (lastKey == null) throw new IllegalStateException();
              AppPropertiesView.this.remove(lastKey);
              lastKey = null;
            }
          };
        }
        @Override public int size() { return AppPropertiesView.this.size(); }
        @Override public boolean contains(Object o) { return AppPropertiesView.this.containsValue(o); }
        @Override public void clear() { AppPropertiesView.this.clear(); }
      };
    }

    @Override
    public Set<Map.Entry<Object, Object>> entrySet() {
      return new AbstractSet<>() {
        @Override public Iterator<Map.Entry<Object, Object>> iterator() {
          Iterator<Map.Entry<Object, Object>> it = snapshot().entrySet().iterator();
          return new Iterator<>() {
            private Map.Entry<Object, Object> last;
            @Override public boolean hasNext() { return it.hasNext(); }
            @Override public Map.Entry<Object, Object> next() {
              Map.Entry<Object, Object> e = it.next();
              last = e;
              return new Map.Entry<>() {
                private Object val = e.getValue();
                @Override public Object getKey() { return e.getKey(); }
                @Override public Object getValue() { return val; }
                @Override public Object setValue(Object value) {
                  Object prev = AppPropertiesView.this.put(e.getKey(), value);
                  Object updated = AppPropertiesView.this.get(e.getKey());
                  if (updated != null) val = updated;
                  return prev;
                }
                @Override public boolean equals(Object o) {
                  return o instanceof Map.Entry<?, ?> other
                      && Objects.equals(e.getKey(), other.getKey())
                      && Objects.equals(val, other.getValue());
                }
                @Override public int hashCode() {
                  return Objects.hashCode(e.getKey()) ^ Objects.hashCode(val);
                }
              };
            }
            @Override public void remove() {
              if (last == null) throw new IllegalStateException();
              AppPropertiesView.this.remove(last.getKey());
              last = null;
            }
          };
        }
        @Override public int size() { return AppPropertiesView.this.size(); }
        @Override public boolean contains(Object o) {
          if (!(o instanceof Map.Entry<?, ?> e) || e.getKey() == null) return false;
          return Objects.equals(AppPropertiesView.this.get(e.getKey()), e.getValue());
        }
        @Override public boolean remove(Object o) {
          if (!(o instanceof Map.Entry<?, ?> e) || e.getKey() == null || e.getValue() == null) return false;
          return AppPropertiesView.this.remove(e.getKey(), e.getValue());
        }
        @Override public void clear() { AppPropertiesView.this.clear(); }
      };
    }

    @Override
    public void list(PrintStream out) {
      snapshot().list(out);
    }

    @Override
    public void list(PrintWriter out) {
      snapshot().list(out);
    }

    @Override
    public void store(Writer writer, String comments) throws IOException {
      snapshot().store(writer, comments);
    }

    @Override
    public void store(OutputStream out, String comments) throws IOException {
      snapshot().store(out, comments);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void save(OutputStream out, String comments) {
      snapshot().save(out, comments);
    }

    @Override
    public void storeToXML(OutputStream os, String comment) throws IOException {
      snapshot().storeToXML(os, comment);
    }

    @Override
    public void storeToXML(OutputStream os, String comment, String encoding) throws IOException {
      snapshot().storeToXML(os, comment, encoding);
    }

    @Override
    public void storeToXML(OutputStream os, String comment, Charset charset) throws IOException {
      snapshot().storeToXML(os, comment, charset);
    }

    @Override
    public synchronized void load(Reader reader) throws IOException {
      Properties tmp = new Properties();
      tmp.load(reader);
      putAll(tmp);
    }

    @Override
    public synchronized void load(InputStream inStream) throws IOException {
      Properties tmp = new Properties();
      tmp.load(inStream);
      putAll(tmp);
    }

    @Override
    public synchronized void loadFromXML(InputStream in) throws IOException {
      Properties tmp = new Properties();
      tmp.loadFromXML(in);
      putAll(tmp);
    }

    @Override
    public synchronized void forEach(BiConsumer<? super Object, ? super Object> action) {
      snapshot().forEach(action);
    }

    @Override
    public synchronized void replaceAll(BiFunction<? super Object, ? super Object, ?> function) {
      Objects.requireNonNull(function);
      for (Map.Entry<Object, Object> e : snapshot().entrySet()) {
        put(e.getKey(), Objects.requireNonNull(function.apply(e.getKey(), e.getValue())));
      }
    }

    @Override
    public synchronized Object putIfAbsent(Object key, Object value) {
      Objects.requireNonNull(key);
      Objects.requireNonNull(value);
      Object cur = get(key);
      return cur != null ? cur : put(key, value);
    }

    @Override
    public synchronized boolean remove(Object key, Object value) {
      Objects.requireNonNull(key);
      if (value == null) return false;
      Object cur = get(key);
      if (!Objects.equals(cur, value)) return false;
      remove(key);
      return true;
    }

    @Override
    public synchronized boolean replace(Object key, Object oldValue, Object newValue) {
      Objects.requireNonNull(key);
      Objects.requireNonNull(oldValue);
      Objects.requireNonNull(newValue);
      Object cur = get(key);
      if (!Objects.equals(cur, oldValue)) return false;
      put(key, newValue);
      return true;
    }

    @Override
    public synchronized Object replace(Object key, Object value) {
      Objects.requireNonNull(key);
      Objects.requireNonNull(value);
      Object cur = get(key);
      return cur != null ? put(key, value) : null;
    }

    @Override
    public synchronized Object computeIfAbsent(Object key, Function<? super Object, ?> mappingFunction) {
      Objects.requireNonNull(key);
      Objects.requireNonNull(mappingFunction);
      Object cur = get(key);
      if (cur != null) return cur;
      Object next = mappingFunction.apply(key);
      if (next != null) put(key, next);
      return next;
    }

    @Override
    public synchronized Object computeIfPresent(Object key, BiFunction<? super Object, ? super Object, ?> remappingFunction) {
      Objects.requireNonNull(key);
      Objects.requireNonNull(remappingFunction);
      Object cur = get(key);
      if (cur == null) return null;
      Object next = remappingFunction.apply(key, cur);
      if (next != null) put(key, next);
      else remove(key);
      return next;
    }

    @Override
    public synchronized Object compute(Object key, BiFunction<? super Object, ? super Object, ?> remappingFunction) {
      Objects.requireNonNull(key);
      Objects.requireNonNull(remappingFunction);
      Object cur = get(key);
      Object next = remappingFunction.apply(key, cur);
      if (next != null) put(key, next);
      else if (cur != null) remove(key);
      return next;
    }

    @Override
    public synchronized Object merge(Object key, Object value, BiFunction<? super Object, ? super Object, ?> remappingFunction) {
      Objects.requireNonNull(key);
      Objects.requireNonNull(value);
      Objects.requireNonNull(remappingFunction);
      Object cur = get(key);
      Object next = cur == null ? value : remappingFunction.apply(cur, value);
      if (next != null) put(key, next);
      else remove(key);
      return next;
    }

    @Override
    public synchronized String toString() {
      return snapshot().toString();
    }

    @Override
    public synchronized boolean equals(Object o) {
      if (o == this) return true;
      return snapshot().equals(o);
    }

    @Override
    public synchronized int hashCode() {
      return snapshot().hashCode();
    }

    @Override
    public synchronized Object clone() {
      return snapshot();
    }

    /** Serialize a plain Properties snapshot rather than the empty backing map of this live view. */
    private Object writeReplace() {
      return snapshot();
    }
  }
}
