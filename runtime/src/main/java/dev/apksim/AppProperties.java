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
import java.util.Spliterator;
import java.util.Spliterators;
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
 * or cleared on the host JVM by app code. An app that replaces all of them ({@code System.setProperties}) gets a set of
 * its own, and the host's object is kept as it was for when the app puts the old one back.
 *
 * <p>A test run reads, writes and clears the host's {@code System} properties, and {@code System.getProperties()} is the
 * host's object: tests save, replace and restore them, and read {@code apksim.*} and the host's {@code os.name} there.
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

  /** Whether this is a test run, as it was before app code could replace the properties that say so. */
  private static volatile boolean testRun = TestActivities.testRun();

  /** The view of the host's own properties, which the app has until it replaces them. */
  private static final AppPropertiesView VIEW = new AppPropertiesView(null);

  /** Snapshot of ordinary writable properties before app code runs, used by {@link #setProperties(Properties)} on null. */
  private static volatile Map<Object, Object> initialOrdinary = captureOrdinary();

  public static String getProperty(String key) {
    checkKey(key);
    return testRun ? testRunProperty(key) : current().read(key);
  }

  public static String getProperty(String key, String def) {
    String v = getProperty(key);
    return v != null ? v : def;
  }

  public static String setProperty(String key, String value) {
    checkKey(key);
    Objects.requireNonNull(value);
    if (testRun) {
      boolean ours = answersOtherwise(key);
      String mine = ours ? testRunProperty(key) : null;
      String was = System.setProperty(key, value);
      return ours ? mine : was;
    }
    Object prev = current().putObject(key, value);
    return prev instanceof String s ? s : null;
  }

  public static String clearProperty(String key) {
    checkKey(key);
    if (testRun) {
      boolean ours = answersOtherwise(key);
      String mine = ours ? testRunProperty(key) : null;
      String was = System.clearProperty(key);
      return ours ? mine : was;
    }
    Object prev = current().removeObject(key);
    return prev instanceof String s ? s : null;
  }

  public static Properties getProperties() {
    if (testRun) return System.getProperties();
    return current();
  }

  public static void setProperties(Properties props) {
    if (testRun) {
      System.setProperties(props);
      return;
    }
    synchronized (VIEW) {
      Properties host = host();
      // One of the views is put back as it is. Anything else is copied, as libcore's setProperties does: a new set.
      AppPropertiesView next = props instanceof AppPropertiesView view ? view
          : props instanceof Replaced replaced ? replaced.view
          : copy(props != null ? props : initial());
      System.setProperties(next == VIEW ? host : new Replaced(host, next));
    }
  }

  /** What the app has now. */
  private static AppPropertiesView current() {
    return System.getProperties() instanceof Replaced replaced ? replaced.view : VIEW;
  }

  /** The host's own object, also while the app's replacement is installed over it. */
  private static Properties host() {
    Properties now = System.getProperties();
    return now instanceof Replaced replaced ? replaced.host : now;
  }

  private static AppPropertiesView copy(Properties props) {
    Map<Object, Object> incoming = new LinkedHashMap<>();
    // With the defaults' too (new Properties(System.getProperties())), which a device drops: apps have had them here.
    for (String name : props.stringPropertyNames()) {
      String value = props.getProperty(name);
      if (value != null) incoming.put(name, value);
    }
    incoming.putAll(props);
    AppPropertiesView view = new AppPropertiesView(new Properties());
    incoming.forEach(view::put);
    return view;
  }

  /** Keys the app added to the host's set: a set that replaces it does not have them, and neither then does the host. */
  private static final Set<Object> appAdded = ConcurrentHashMap.newKeySet();

  /** What the app starts with, for {@code setProperties(null)}. */
  private static Properties initial() {
    Properties out = new Properties();
    out.putAll(initialOrdinary);
    return out;
  }

  /** A test run's getProperty: ART's values over the host's, which the test may have set. */
  private static String testRunProperty(String key) {
    String android = testRunAndroid(key);
    if (android != null) return android;
    if (DESKTOP.contains(key)) return changed(key, null);
    return System.getProperty(key);
  }

  private static String testRunAndroid(String key) {
    return switch (key) {
      case "user.home" -> changed(key, "");  // Android lets an app set this one
      case "user.dir" -> changed(key, "/");
      case "http.agent" -> System.getProperty(key) == null ? userAgent() : null;
      default -> fixedProperty(key);
    };
  }

  /** Whether a test run's getProperty says something else than System does for this one. */
  private static boolean answersOtherwise(String key) {
    return DESKTOP.contains(key) || testRunAndroid(key) != null;
  }

  private static String changed(String key, String android) {
    String now = System.getProperty(key);
    return Objects.equals(now, hosts.get(key)) ? android : now;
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

  private static boolean isFixed(Object key) {
    return key instanceof String s && FIXED_KEY_SET.contains(s);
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
    return key.startsWith("robolectric.");
  }

  /** The host's values of the properties an app may set over, captured before app code runs. */
  private static volatile Map<String, String> hosts = hosts();

  private static Map<String, String> hosts() {
    Map<String, String> out = new java.util.HashMap<>();
    for (String k : DESKTOP) out.put(k, System.getProperty(k));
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
      testRun = TestActivities.testRun();
      if (System.getProperties() instanceof Replaced replaced) System.setProperties(replaced.host);
      VIEW.overrides.clear();
      appAdded.clear();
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

  /** A Properties over something else: the compound operations in terms of {@code get}, {@code put} and {@code remove}. */
  private abstract static class Delegating extends Properties {
    /** A copy of everything, as a plain set. */
    abstract Properties contents();

    /** Whether writes of this key are ignored. */
    boolean fixed(Object key) {
      return false;
    }

    @Override
    public synchronized void forEach(BiConsumer<? super Object, ? super Object> action) {
      contents().forEach(action);
    }

    @Override
    public synchronized void replaceAll(BiFunction<? super Object, ? super Object, ?> function) {
      Objects.requireNonNull(function);
      for (Map.Entry<Object, Object> e : contents().entrySet()) {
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
      if (value == null || fixed(key)) return false;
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
      if (fixed(key)) return false;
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
      if (cur == null || fixed(key)) return cur;
      Object next = remappingFunction.apply(key, cur);
      if (next != null) put(key, next);
      else remove(key);
      return next;
    }

    @Override
    public synchronized Object compute(Object key, BiFunction<? super Object, ? super Object, ?> remappingFunction) {
      Objects.requireNonNull(key);
      Objects.requireNonNull(remappingFunction);
      if (fixed(key)) return null;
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
      if (fixed(key)) return cur;
      Object next = cur == null ? value : remappingFunction.apply(cur, value);
      if (next != null) put(key, next);
      else remove(key);
      return next;
    }

    @Override
    public synchronized String toString() {
      return contents().toString();
    }

    @Override
    public synchronized boolean equals(Object o) {
      if (o == this) return true;
      return contents().equals(o);
    }

    @Override
    public synchronized int hashCode() {
      return contents().hashCode();
    }

    @Override
    public synchronized Object clone() {
      return contents();
    }

    /** Serialize a plain Properties copy rather than the empty backing map. */
    protected Object writeReplace() {  // not private: a subclass is what is serialized
      return contents();
    }
  }

  /**
   * The app's view of a set of properties: reads filter out engine/desktop keys and apply ART values, writes of those
   * and of fixed keys never reach the set. The set is the host's own until the app replaces it ({@link #copy}).
   */
  private static final class AppPropertiesView extends Delegating {
    /** The app's replacement set, or null for the host's own. */
    private final Properties replacement;

    /** App-side values for shadowed keys (robolectric.*, DESKTOP, user.home, user.dir) and cleared host-protected keys. */
    final ConcurrentHashMap<String, Object> overrides = new ConcurrentHashMap<>();

    AppPropertiesView(Properties replacement) {
      this.replacement = replacement;
    }

    Properties store() {
      return replacement != null ? replacement : host();
    }

    String read(String key) {
      String fixed = fixedProperty(key);
      if (fixed != null) return fixed;
      if (isShadowed(key)) {
        Object v = overrides.get(key);
        if (v == CLEARED) return null;
        if (v != null) return v instanceof String s ? s : null;
        return defaultShadowed(key);
      }
      if (overrides.get(key) == CLEARED) return null;
      String v = store().getProperty(key);
      return v == null && "http.agent".equals(key) ? userAgent() : v;
    }

    private Object getObject(String key) {
      String fixed = fixedProperty(key);
      if (fixed != null) return fixed;
      if (isShadowed(key)) {
        Object v = overrides.get(key);
        if (v == CLEARED) return null;
        return v != null ? v : defaultShadowed(key);
      }
      if (overrides.get(key) == CLEARED) return null;
      Object v = store().get(key);
      return v == null && "http.agent".equals(key) ? userAgent() : v;
    }

    synchronized Object putObject(String key, Object value) {
      String fixed = fixedProperty(key);
      if (fixed != null) return fixed;  // Never overwrite host os.name, java.vm.name, etc.
      if (isShadowed(key)) {
        Object prev = overrides.put(key, value);
        if (prev == CLEARED) return null;
        return prev != null ? prev : defaultShadowed(key);
      }
      boolean wasCleared = overrides.remove(key, CLEARED);
      Object prev = store().put(key, value);
      if (replacement == null && prev == null) appAdded.add(key);
      if (wasCleared) return null;
      return prev == null && "http.agent".equals(key) ? userAgent() : prev;
    }

    synchronized Object removeObject(String key) {
      if (FIXED_KEY_SET.contains(key)) return null;  // as libcore's PropertiesWithNonOverrideableDefaults answers
      if (isShadowed(key)) {
        String def = defaultShadowed(key);
        if (def != null) {
          Object prev = overrides.put(key, CLEARED);
          if (prev == CLEARED) return null;
          return prev != null ? prev : def;
        }
        Object prev = overrides.remove(key);
        return prev == CLEARED ? null : prev;
      }
      if (replacement == null && isHostProtected(key)) {
        Object prev = overrides.put(key, CLEARED);
        return prev == CLEARED ? null : store().get(key);
      }
      Object prev = getObject(key);
      if (replacement != null) overrides.put(key, CLEARED);  // and the host no longer has its own either (Replaced)
      store().remove(key);
      return prev;
    }

    @Override boolean fixed(Object key) {
      return isFixed(key);
    }

    @Override Properties contents() {
      return snapshot();
    }

    Properties snapshot() {
      Properties snap = new Properties();
      for (Map.Entry<Object, Object> e : store().entrySet()) {
        Object k = e.getKey();
        Object v = e.getValue();
        if (k == null || v == null) continue;
        if (k instanceof String s) {
          if (fixedProperty(s) != null || isShadowed(s)) continue;
          if (overrides.get(s) == CLEARED) continue;
        }
        snap.put(k, v);
      }
      for (String k : FIXED_KEYS) {
        String v = fixedProperty(k);
        if (v != null) snap.put(k, v);
      }
      if (!snap.containsKey("http.agent") && overrides.get("http.agent") != CLEARED) snap.put("http.agent", userAgent());
      Object home = getObject("user.home");
      if (home != null) snap.put("user.home", home);
      Object dir = getObject("user.dir");
      if (dir != null) snap.put("user.dir", dir);
      for (Map.Entry<String, Object> e : overrides.entrySet()) {
        Object v = e.getValue();
        if (v != CLEARED) snap.put(e.getKey(), v);
      }
      return snap;
    }

    @Override
    public String getProperty(String key) {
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
      return store().get(key);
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
      return store().put(key, value);
    }

    @Override
    public synchronized Object remove(Object key) {
      Objects.requireNonNull(key);
      if (key instanceof String s) return removeObject(s);
      return store().remove(key);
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
        @Override public Spliterator<Object> spliterator() {
          return Spliterators.spliteratorUnknownSize(iterator(), Spliterator.DISTINCT);  // not sized: size() is another snapshot's
        }
        @Override public int size() { return AppPropertiesView.this.size(); }
        @Override public boolean contains(Object o) { return AppPropertiesView.this.containsKey(o); }
        @Override public boolean remove(Object o) { return AppPropertiesView.this.remove(o) != null; }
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
        @Override public Spliterator<Object> spliterator() {
          return Spliterators.spliteratorUnknownSize(iterator(), 0);  // not sized: size() is another snapshot's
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
                @Override public String toString() {
                  return e.getKey() + "=" + val;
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
        @Override public Spliterator<Map.Entry<Object, Object>> spliterator() {
          return Spliterators.spliteratorUnknownSize(iterator(), Spliterator.DISTINCT);  // not sized: size() is another snapshot's
        }
        @Override public int size() { return AppPropertiesView.this.size(); }
        @Override public boolean contains(Object o) {
          if (!(o instanceof Map.Entry<?, ?> e) || e.getKey() == null) return false;
          return e.getValue() != null && e.getValue().equals(AppPropertiesView.this.get(e.getKey()));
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
  }

  /**
   * What {@code System} has while the app has replaced its properties: the app's values, so that the host's proxy
   * selector and the like follow them, over the host's own keys, which an app's new set lacks (java.io.tmpdir,
   * apksim.*, robolectric.*). Writes through it are the host's or an exempt library's: they go to the host's object and
   * to the app's set. Listing its names lists the host's.
   */
  private static final class Replaced extends Delegating {
    final Properties host;
    final AppPropertiesView view;

    Replaced(Properties host, AppPropertiesView view) {
      this.host = host;
      this.view = view;
    }

    private static boolean hostOnly(Object key) {
      // apksim.* first, and no computed values: both would read properties through this again.
      return key instanceof String s && (isHostProtected(s) || engines(s) || DESKTOP.contains(s) || FIXED_KEY_SET.contains(s)
          || "user.home".equals(s) || "user.dir".equals(s));
    }

    @Override
    public Object get(Object key) {
      if (hostOnly(key)) return host.get(key);
      if (view.overrides.get(key) == CLEARED) return null;
      Object v = view.store().get(key);
      return v != null || appAdded.contains(key) ? v : host.get(key);
    }

    @Override public String getProperty(String key) {
      return get(key) instanceof String s ? s : null;
    }

    @Override public Object getOrDefault(Object key, Object def) {
      Object v = get(key);
      return v != null ? v : def;
    }

    @Override public boolean containsKey(Object key) { return get(key) != null; }

    @Override public synchronized Object put(Object key, Object value) {
      Object prev = get(key);
      host.put(key, value);
      appAdded.remove(key);
      if (!hostOnly(key)) {
        view.overrides.remove(key, CLEARED);
        view.store().put(key, value);
      }
      return prev;
    }

    @Override public synchronized Object remove(Object key) {
      Object prev = get(key);
      host.remove(key);
      if (!hostOnly(key)) view.store().remove(key);
      return prev;
    }

    @Override public synchronized void putAll(Map<?, ?> all) { all.forEach(this::put); }
    @Override public synchronized void clear() { List.copyOf(host.keySet()).forEach(this::remove); }

    @Override Properties contents() {
      Properties out = new Properties();
      out.putAll(host);
      return out;
    }

    @Override public Set<String> stringPropertyNames() { return host.stringPropertyNames(); }
    @Override public Enumeration<?> propertyNames() { return host.propertyNames(); }
    @Override public Enumeration<Object> keys() { return host.keys(); }
    @Override public Enumeration<Object> elements() { return host.elements(); }
    @Override public Set<Object> keySet() { return host.keySet(); }
    @Override public Collection<Object> values() { return host.values(); }
    @Override public Set<Map.Entry<Object, Object>> entrySet() { return host.entrySet(); }
    @Override public boolean contains(Object value) { return host.contains(value); }
    @Override public boolean containsValue(Object value) { return host.containsValue(value); }
    @Override public int size() { return host.size(); }
    @Override public boolean isEmpty() { return host.isEmpty(); }
  }
}
