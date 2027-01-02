package dev.apksim;

/**
 * What {@link System#getProperty} answers app code: ART's values, not HotSpot's. Libraries find out where they run from
 * these: JNA's {@code Platform.isAndroid()} wants an {@code os.name} starting with "Linux" and a {@code java.vm.name} of
 * "Dalvik", OkHttp the latter, and a large chat app picks the class its native code is built for by whether
 * {@code java.specification.vendor} has "android" in it (without it a handle stayed 0, and the library crashed). With the
 * host's they look for desktop libraries and paths.
 *
 * <p>The values are AOSP's: {@code java.lang.AndroidHardcodedSystemProperties}, {@code sun.misc.Version} and
 * {@code System.initUnchangeableSystemProperties} in libcore. Only translated code calls here, and of it not Mockito,
 * Byte Buddy, Objenesis and MockK (MethodTranslator), which work on HotSpot's classes; apksim and Robolectric read the
 * host's own. {@code System.getProperties()} and a call by reflection still give the host's: the Properties it returns is
 * the one Robolectric and the JDK read, and an app writes to it too.
 *
 * <p>The engine's {@code robolectric.*} switches are null here too. They stay set: Robolectric reads some of them at every
 * relayout or PixelCopy, and another process of the app's is started with them, so {@code System.getProperties()} still
 * lists them.
 */
public final class AppProperties {
  private AppProperties() {}

  /** Those only a desktop JVM has: null on Android, unless the app set one itself. */
  private static final java.util.Set<String> DESKTOP = java.util.Set.of("java.vendor.version", "java.vendor.url.bug",
      "java.version.date", "java.vm.info", "java.vm.compressedOopsMode", "java.specification.maintenance.version", "jdk.debug",
      "native.encoding", "stdout.encoding", "stderr.encoding", "stdin.encoding", "sun.jnu.encoding", "sun.arch.data.model",
      "sun.boot.library.path", "sun.cpu.endian", "sun.io.unicode.encoding", "sun.java.command", "sun.java.launcher",
      "sun.management.compiler", "apple.awt.application.name");

  public static String getProperty(String key) {
    if (key != null) {
      String v = androidProperty(key);
      if (v != null) return v;
      if (DESKTOP.contains(key) || engines(key)) return changed(key, null);
    }
    return System.getProperty(key);  // which throws for a null, as Android's does
  }

  public static String getProperty(String key, String def) {
    String v = getProperty(key);
    return v != null ? v : def;
  }

  // The other ways to a property, which read System's own. Boolean.getBoolean, Integer.getInteger and Long.getLong are
  // the JDK's, over the answers above; setting and clearing one say what was there in those answers too.

  // For any other property the answer is the write's own, so that of two threads setting one only one is told it was new.

  public static String setProperty(String key, String value) {
    boolean ours = answers(key);
    String mine = ours ? getProperty(key) : null;
    String was = System.setProperty(key, value);  // which throws for a null or empty key, and a null value
    return ours ? mine : was;
  }

  public static String clearProperty(String key) {
    boolean ours = answers(key);
    String mine = ours ? getProperty(key) : null;
    String was = System.clearProperty(key);
    return ours ? mine : was;
  }

  /** Whether getProperty says something else than System does for this one. */
  private static boolean answers(String key) {
    return key != null && !key.isEmpty() && (DESKTOP.contains(key) || engines(key) || androidProperty(key) != null);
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

  private static String androidProperty(String key) {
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
      case "user.home" -> changed(key, "");  // Android lets an app set this one
      case "user.dir" -> changed(key, "/");
      case "user.name" -> userName();
      case "http.agent" -> System.getProperty(key) == null ? userAgent() : null;
      default -> null;
    };
  }

  /** One that the engine under the app reads: no device has it. A test run sees them, as it did. */
  private static boolean engines(String key) {
    return key.startsWith("robolectric.") && !TestActivities.testRun();
  }

  /** The host's values of the properties an app may set over. */
  private static volatile java.util.Map<String, String> hosts = hosts();

  private static java.util.Map<String, String> hosts() {
    java.util.Map<String, String> out = new java.util.HashMap<>();
    for (String k : DESKTOP) out.put(k, System.getProperty(k));
    for (String k : System.getProperties().stringPropertyNames()) if (engines(k)) out.put(k, System.getProperty(k));
    out.put("user.home", System.getProperty("user.home"));
    out.put("user.dir", System.getProperty("user.dir"));
    out.put("user.name", System.getProperty("user.name"));
    return out;
  }

  /** Before any app code (Main): one the app sets before it first asks for any is the app's, and a standby has the launch's folder. */
  static void beforeApp() {
    hosts = hosts();
  }

  /** Sets one of the engine's after the app has started, which is not the app setting it. */
  static synchronized void setEngines(String key, String value) {
    System.setProperty(key, value);
    java.util.Map<String, String> out = new java.util.HashMap<>(hosts);
    if (engines(key)) out.put(key, value);
    hosts = out;
  }

  /** The computer's own user.home or user.name, whatever the app has set since. */
  static String hostProperty(String key) {
    return hosts.get(key);
  }

  private static String changed(String key, String android) {
    String now = System.getProperty(key);
    return java.util.Objects.equals(now, hosts.get(key)) ? android : now;
  }

  /** getpwuid's name for the app's uid: user 0's 124th app is u0_a123. */
  private static String userName() {
    int uid = android.os.Process.myUid();
    int app = uid % 100000;
    return app >= 10000 && app < 20000 ? "u" + uid / 100000 + "_a" + (app - 10000) : "u0_a0";
  }

  /** As RuntimeInit.getDefaultUserAgent makes it (of RELEASE_OR_CODENAME, which Robolectric's build.prop lacks). */
  private static String userAgent() {
    StringBuilder s = new StringBuilder("Dalvik/2.1.0 (Linux; U; Android ").append(android.os.Build.VERSION.RELEASE);
    if ("REL".equals(android.os.Build.VERSION.CODENAME) && !android.os.Build.MODEL.isEmpty()) s.append("; ").append(android.os.Build.MODEL);
    if (!android.os.Build.ID.isEmpty()) s.append(" Build/").append(android.os.Build.ID);
    return s.append(')').toString();
  }
}
