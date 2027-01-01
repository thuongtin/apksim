package dev.apksim;

import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * android.system.Os's environment calls (LocalSockets.ShadowSimLinux): getenv, setenv, unsetenv and environ, over an
 * app-scoped environment, which the app code's System.getenv reads too (MethodTranslator). apksim's own code, compiled
 * by javac, keeps the process's.
 *
 * <p>The initial snapshot is taken lazily from {@link System#getenv()} (HotSpot's startup snapshot, never walking the
 * live C {@code char **environ} that host threads such as GTK in native/linux/webview_linux.c may reallocate) with
 * Android's standard {@code PATH}, {@code ANDROID_ROOT}, {@code ANDROID_DATA} and {@code ANDROID_STORAGE} applied. The
 * app's {@code System.getenv} reads it too (MethodTranslator). Mutations
 * stay away from the host process's environment and so from simulator settings, but for {@code TZ}, which the host's
 * {@code localtime} reads there (native/bionic_common.c). Once {@link ElfLoader}
 * loads {@code libelfloader}, {@link #attachNative()} transfers the table into {@code native/bionic_common.c}'s
 * mutex-protected store so Java ({@code Os.*}) and loaded ELF code ({@code getenv}/{@code setenv}/{@code unsetenv}/
 * {@code putenv}/{@code clearenv}/{@code environ}) share one app-scoped environment.
 */
public final class OsEnv {
  private OsEnv() {}

  /** bionic's _PATH_DEFPATH, which init gives every process. */
  static final String PATH = "/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/apex/com.android.virt/bin:"
      + "/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin";

  private static final Object LOCK = new Object();
  private static LinkedHashMap<String, String> env;
  private static boolean nativeAttached;
  private static final Set<String> CHANGED = new HashSet<>();

  /**
   * In one of the app's other processes (--processes declared), what the launch passed arrives under this prefix and the
   * variable's name (AppProcesses.start): a name of apksim's own, which that process's launcher neither drops nor uses.
   */
  static final String FOR_OTHER_PROCESS = "APKSIM_APP_ENV_";

  /** The names the launch passed on purpose (--env, APKSIM_PASS_ENV, beam's config env): their values stay whole. */
  static Set<String> given() {
    return new HashSet<>(Arrays.asList(System.getProperty("apksim.env.given", "").split(",")));
  }

  /** What the app's process starts with: the host's variables without the computer's own values. */
  static LinkedHashMap<String, String> initialSnapshot() {
    LinkedHashMap<String, String> map = new LinkedHashMap<>(System.getenv());
    Map<String, String> passed = new LinkedHashMap<>(map);
    passed.keySet().retainAll(given());
    if (System.getProperty("apksim.process") != null) {
      System.getenv().forEach((name, value) -> {
        if (name.startsWith(FOR_OTHER_PROCESS)) passed.put(name.substring(FOR_OTHER_PROCESS.length()), value);
      });
    }
    dropMacValues(map, AppProperties.hostProperty("user.home"), AppProperties.hostProperty("user.name"));
    map.putAll(passed);
    // Match what Android's init gives every app process and what native/bionic_common.c supplies.
    if (!passed.containsKey("PATH")) map.put("PATH", PATH);  // A PATH the launch passed (--env) stays as written.
    map.put("ANDROID_ROOT", "/system");
    map.put("ANDROID_DATA", "/data");
    map.put("ANDROID_STORAGE", "/storage");
    return map;
  }

  /**
   * The launcher lets the JVM have the account's variables and apksim's switches (app_env_ok); an app's Os.getenv and
   * native getenv do not get them. Only the computer's own values go (initialSnapshot puts back what was passed).
   */
  private static void dropMacValues(Map<String, String> map, String home, String user) {
    map.keySet().removeIf(name -> name.startsWith("APKSIM_"));
    map.remove("USER", user);
    map.remove("LOGNAME", user);
    if (home == null || home.length() < 2) return;
    String path = map.get("PATH");
    if (path != null) {
      map.put("PATH", String.join(":", java.util.Arrays.stream(path.split(":")).filter(e -> !under(e, home)).toList()));
    }
    for (String name : new String[] {"HOME", "SHELL", "XDG_CONFIG_HOME", "XDG_STATE_HOME", "XDG_CACHE_HOME", "JAVA_HOME",
        "ANDROID_HOME", "ANDROID_SDK_ROOT"}) {
      String value = map.get(name);
      if (value != null && under(value, home)) map.remove(name);
    }
  }

  private static boolean under(String path, String folder) {
    return path.equals(folder) || path.startsWith(folder + "/");
  }

  private static LinkedHashMap<String, String> table() {
    if (env == null) env = initialSnapshot();
    return env;
  }

  /** Hands the app-scoped environment to native/bionic_common.c once libelfloader is loaded. */
  static void attachNative() {
    synchronized (LOCK) {
      if (nativeAttached) return;
      ElfLoader.nativeEnvInit(pack(table()));
      env = null;
      nativeAttached = true;
    }
  }

  /** Restores the initial app-scoped snapshot between tests (SimRunner.SimTestEnvironment.resetState). */
  static void reset() {
    synchronized (LOCK) {
      CHANGED.clear();
      if (nativeAttached) {
        ElfLoader.nativeEnvInit(pack(initialSnapshot()));
      } else {
        env = null;
      }
    }
  }

  /** The app code's {@code System.getenv()}: unmodifiable, as Android's, and what Os.environ has now. */
  public static Map<String, String> appEnvironment() {
    Map<String, String> map = new LinkedHashMap<>();
    for (String entry : environ()) {
      int equals = entry.indexOf('=', 1);
      if (equals > 0) map.put(entry.substring(0, equals), entry.substring(equals + 1));
    }
    return Collections.unmodifiableMap(map);
  }

  /** Android.system.Os.getenv, and the app code's {@code System.getenv(name)}. */
  public static String getenv(String name) {
    Objects.requireNonNull(name, "name == null");
    if (invalidName(name)) return null;
    synchronized (LOCK) {
      if (nativeAttached) {
        byte[] value = ElfLoader.nativeGetenv(name.getBytes(StandardCharsets.UTF_8));
        return value == null ? null : new String(value, StandardCharsets.UTF_8);
      }
      return table().get(name);
    }
  }

  /**
   * The names Os.setenv wrote or Os.unsetenv removed, whatever they hold now: what a program the app starts takes from
   * the app (AppExec), with what differs from {@link #initialSnapshot}.
   */
  static Set<String> changed() {
    synchronized (LOCK) {
      return new HashSet<>(CHANGED);
    }
  }

  static void setenv(String name, String value, boolean overwrite) throws ErrnoException {
    Objects.requireNonNull(name, "name == null");
    Objects.requireNonNull(value, "value == null");
    if (invalidName(name)) throw new ErrnoException("setenv", OsConstants.EINVAL);
    int nul = value.indexOf('\0');
    String clean = nul >= 0 ? value.substring(0, nul) : value;
    synchronized (LOCK) {
      if (overwrite || getenv(name) == null) CHANGED.add(name);
      if (nativeAttached) {
        int err = ElfLoader.nativeSetenv(
            name.getBytes(StandardCharsets.UTF_8), clean.getBytes(StandardCharsets.UTF_8), overwrite);
        if (err != 0) throw new ErrnoException("setenv", err);
        return;
      }
      LinkedHashMap<String, String> map = table();
      if (overwrite || !map.containsKey(name)) map.put(name, clean);
    }
  }

  static void unsetenv(String name) throws ErrnoException {
    Objects.requireNonNull(name, "name == null");
    if (invalidName(name)) throw new ErrnoException("unsetenv", OsConstants.EINVAL);
    synchronized (LOCK) {
      CHANGED.add(name);
      if (nativeAttached) {
        int err = ElfLoader.nativeUnsetenv(name.getBytes(StandardCharsets.UTF_8));
        if (err != 0) throw new ErrnoException("unsetenv", err);
        return;
      }
      table().remove(name);
    }
  }

  static String[] environ() {
    synchronized (LOCK) {
      if (nativeAttached) {
        return unpack(ElfLoader.nativeEnviron());
      }
      LinkedHashMap<String, String> map = table();
      String[] out = new String[map.size()];
      int i = 0;
      for (Map.Entry<String, String> e : map.entrySet()) {
        out[i++] = e.getKey() + "=" + e.getValue();
      }
      return out;
    }
  }

  private static boolean invalidName(String name) {
    return name.isEmpty() || name.indexOf('=') >= 0 || name.indexOf('\0') >= 0;
  }

  private static byte[] pack(Map<String, String> map) {
    ByteArrayOutputStream out = new ByteArrayOutputStream(map.size() * 32);
    for (Map.Entry<String, String> e : map.entrySet()) {
      String k = e.getKey(), v = e.getValue();
      if (k == null || v == null || invalidName(k)) continue;
      int nul = v.indexOf('\0');
      if (nul >= 0) v = v.substring(0, nul);
      byte[] kb = k.getBytes(StandardCharsets.UTF_8);
      byte[] vb = v.getBytes(StandardCharsets.UTF_8);
      out.write(kb, 0, kb.length);
      out.write('=');
      out.write(vb, 0, vb.length);
      out.write(0);
    }
    return out.toByteArray();
  }

  private static String[] unpack(byte[] packed) {
    if (packed == null || packed.length == 0) return new String[0];
    List<String> out = new ArrayList<>();
    int start = 0;
    for (int i = 0; i < packed.length; i++) {
      if (packed[i] == 0) {
        out.add(new String(packed, start, i - start, StandardCharsets.UTF_8));
        start = i + 1;
      }
    }
    return out.toArray(new String[0]);
  }
}
