package dev.apksim;

import dev.apksim.dex.ArtAccess;
import java.lang.reflect.Method;

import java.io.Closeable;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.robolectric.RuntimeEnvironment;

/**
 * The programs app code runs ({@code Runtime.exec}, {@code ProcessBuilder}), answered by the simulated shell
 * ({@link AdbShell}) instead of being started on the host, where {@code id}, {@code hostname} or {@code ls /Users} told an
 * app the Mac's user and machine. The translator sends app code's calls here. The app's shell has an app's rights, not
 * adb's: its own uid, no serial number, no grants, its own files only. A program that is not here is the IOException a
 * device gives. No process is started.
 *
 * <p>A command that ends by itself runs on the calling thread before {@code start} returns, as some ask the main thread
 * for their answer and the app may be reading on it. One that waits ({@code logcat}, {@code sleep}, a shell reading its
 * input) runs on a thread that {@code destroy} ends.
 */
public final class AppExec {
  private AppExec() {}

  /** Programs that answer. */
  private static final Set<String> PROGRAMS = Set.of("cat", "chmod", "date", "df", "echo", "env", "false", "getprop", "grep",
      "hostname", "id", "log", "logcat", "ls", "mkdir", "nice", "pidof", "ping", "pm", "printenv", "ps", "pwd", "rm",
      "settings", "sh", "sleep", "touch", "true", "uname", "which", "whoami");

  /** Programs a device has that need the shell's or root's rights: they start and are refused. */
  private static final Set<String> REFUSED = Set.of("am", "atrace", "cmd", "dumpsys", "input", "monkey", "perfetto",
      "run-as", "screencap", "screenrecord", "setprop", "svc", "uiautomator", "wm");

  /** A device's pipe: a writer waits while it is full. */
  private static final int PIPE = 64 * 1024;

  // ---------------------------------------------------------------- the calls the translator sends here

  public static Process exec(Runtime r, String command) throws IOException {
    return exec(r, command, null, null);
  }

  public static Process exec(Runtime r, String command, String[] env) throws IOException {
    return exec(r, command, env, null);
  }

  public static Process exec(Runtime r, String command, String[] env, File dir) throws IOException {
    if (command.isEmpty()) throw new IllegalArgumentException("Empty command");
    StringTokenizer words = new StringTokenizer(command);
    String[] argv = new String[words.countTokens()];
    for (int i = 0; i < argv.length; i++) argv[i] = words.nextToken();
    return exec(r, argv, env, dir);
  }

  public static Process exec(Runtime r, String[] argv) throws IOException {
    return exec(r, argv, null, null);
  }

  public static Process exec(Runtime r, String[] argv, String[] env) throws IOException {
    return exec(r, argv, env, null);
  }

  public static Process exec(Runtime r, String[] argv, String[] env, File dir) throws IOException {
    java.util.Objects.requireNonNull(r);
    return start(new ProcessBuilder(argv.clone()).directory(dir), null, environment(env));
  }

  public static Process start(ProcessBuilder b) throws IOException {
    return start(b, null, environmentOf(b));
  }

  // ---------------------------------------------------------------- the environment

  /** The builders whose map is the app's environment. */
  private static final Set<ProcessBuilder> SEEDED = Collections.newSetFromMap(new WeakHashMap<>());

  /**
   * {@code ProcessBuilder.environment()} for app code. The JDK's map starts as this process's environment, the Mac's: the
   * first call puts in its place what the device gives a program, and the app's edits are then the program's as written.
   */
  public static Map<String, String> environment(ProcessBuilder b) {
    Map<String, String> map = b.environment();
    synchronized (SEEDED) {
      if (!SEEDED.contains(b)) {
        map.clear();
        map.putAll(deviceEnvironment());
        SEEDED.add(b);
      }
    }
    return map;
  }

  /** What {@code b}'s program gets. */
  private static Map<String, String> environmentOf(ProcessBuilder b) {
    synchronized (SEEDED) {
      if (SEEDED.contains(b)) return new LinkedHashMap<>(b.environment());
    }
    return environment(b.environment());
  }

  /** What a device gives every app's process. */
  private static Map<String, String> deviceEnvironment() {
    Map<String, String> env = new LinkedHashMap<>();
    env.put("PATH", "/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/system_ext/bin:/system/bin"
        + ":/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin");
    env.put("ANDROID_BOOTLOGO", "1");
    env.put("ANDROID_ROOT", "/system");
    env.put("ANDROID_ASSETS", "/system/app");
    env.put("ANDROID_DATA", "/data");
    env.put("ANDROID_STORAGE", "/storage");
    env.put("ANDROID_ART_ROOT", "/apex/com.android.art");
    env.put("ANDROID_I18N_ROOT", "/apex/com.android.i18n");
    env.put("ANDROID_TZDATA_ROOT", "/apex/com.android.tzdata");
    env.put("EXTERNAL_STORAGE", "/sdcard");
    env.put("ASEC_MOUNTPOINT", "/mnt/asec");
    env.put("DOWNLOAD_CACHE", "/data/cache");
    env.put("TMPDIR", "/data/data/" + AdbShell.pkg() + "/cache");
    // Then what the app has made of its own environment: what the launch passed on purpose (--env), what it set and
    // what it removed (Os, or setenv in its native code). The rest of its table is the Mac's and stays behind.
    Map<String, String> initial = OsEnv.initialSnapshot(), now = OsEnv.appEnvironment();
    Set<String> own = new HashSet<>(OsEnv.given());
    own.addAll(OsEnv.changed());
    initial.forEach((name, value) -> {
      if (!value.equals(now.get(name))) own.add(name);
    });
    now.keySet().stream().filter(name -> !initial.containsKey(name)).forEach(own::add);
    // The Mac's PATH, unless the launch passed one (--env): that one is the programs' as written.
    String inherited = OsEnv.given().contains("PATH") ? null : initial.get("PATH");
    for (String name : own) {
      String value = now.get(name);
      if (value == null) env.remove(name);
      // A PATH built on the one the app started with is built on the device's.
      else if (name.equals("PATH") && inherited != null && !inherited.isEmpty()) env.put(name, value.replace(inherited, env.getOrDefault(name, "")));
      else env.put(name, value);
    }
    return env;
  }

  /**
   * The program's environment for a builder whose map app code did not take through {@link #environment(ProcessBuilder)}
   * (none, or a method handle it looked up): that map starts as this process's, the Mac's, so an entry that was not
   * changed is not passed on, and one that was removed is removed.
   */
  private static Map<String, String> environment(Map<String, String> given) {
    Map<String, String> host = System.getenv(), seen = OsEnv.initialSnapshot(), env = deviceEnvironment();
    if (host.keySet().stream().noneMatch(given::containsKey)) env.clear();  // cleared
    else host.keySet().stream().filter(k -> !given.containsKey(k)).forEach(env::remove);
    given.forEach((k, v) -> {
      if (!v.equals(host.get(k)) && !v.equals(seen.get(k))) env.put(k, v);
    });
    return env;
  }

  /** {@code Runtime.exec}'s envp, which replaces the environment; null inherits it. */
  private static Map<String, String> environment(String[] envp) {
    Map<String, String> device = deviceEnvironment();
    if (envp == null) return device;
    Map<String, String> env = new LinkedHashMap<>(), seen = OsEnv.initialSnapshot();
    for (String entry : envp) {
      int eq = entry.indexOf('=');
      if (eq <= 0) continue;
      String key = entry.substring(0, eq), value = entry.substring(eq + 1);
      // A copy of this process's own entry (the app read System.getenv) stays the device's.
      if (value.equals(System.getenv(key)) || value.equals(seen.get(key))) value = device.get(key);
      if (value != null) env.put(key, value);
    }
    return env;
  }

  /** {@code target.invoke(receiver, args)} where the app reflected on that call itself, {@code target} starting a program. */
  public static Object invoke(Method target, Object receiver, Object[] args)
      throws IllegalAccessException, java.lang.reflect.InvocationTargetException {
    Method m = replaced(target, receiver, args);
    return m.invoke(receiver, arguments(m, receiver, args));
  }

  /** Each command's output is the next one's input. */
  public static List<Process> startPipeline(List<ProcessBuilder> builders) throws IOException {
    List<Process> all = new ArrayList<>();
    InputStream feed = null;
    boolean started = false;
    try {
      for (ProcessBuilder b : builders) {
        Process p = start(b, feed, environmentOf(b));
        feed = p.getInputStream();
        all.add(p);
      }
      started = true;
    } finally {
      // The caller gets the exception and no handle: what already runs is ended here.
      if (!started) all.forEach(AppExec::end);
    }
    return all;
  }

  private static void end(Process p) {
    p.destroyForcibly();
    try {
      p.waitFor(1, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * The method app code's {@code m.invoke(receiver, args)} runs ({@link JniNames#method}): for one that starts a
   * program, the one here, which gets {@link #arguments}. An argument list of another length is the JDK's to refuse.
   */
  static Method reflected(Method m, Object receiver, Object[] args, Class<?> caller) {
    Class<?> owner = m.getDeclaringClass();
    // invoke of invoke: looked through, or the inner one would start the program.
    if (owner == Method.class && m.getName().equals("invoke") && receiver instanceof Method inner && args != null
        && args.length == 2 && (args[1] == null || args[1] instanceof Object[])
        && (inner.getDeclaringClass() == Runtime.class || inner.getDeclaringClass() == ProcessBuilder.class
            || inner.getDeclaringClass() == Method.class)
        && replaced(inner, args[0], (Object[]) args[1]) != inner && !ArtAccess.onHotSpot(caller)) {
      try {
        return AppExec.class.getMethod("invoke", Method.class, Object.class, Object[].class);
      } catch (NoSuchMethodException e) {
        throw new IllegalStateException(e);
      }
    }
    if (owner != Runtime.class && owner != ProcessBuilder.class) return m;
    return ArtAccess.onHotSpot(caller) ? m : replaced(m, receiver, args);
  }

  /** {@link #reflected} once the caller is known to be the app's. */
  private static Method replaced(Method m, Object receiver, Object[] args) {
    Class<?> owner = m.getDeclaringClass();
    boolean pipeline = m.getName().equals("startPipeline");
    boolean runs = pipeline || (owner == Runtime.class ? m.getName().equals("exec")
        : m.getName().equals("start") || m.getName().equals("environment"));
    if (!runs || !pipeline && !owner.isInstance(receiver) || (args == null ? 0 : args.length) != m.getParameterCount()) return m;
    List<Class<?>> parameters = new ArrayList<>(List.of(m.getParameterTypes()));
    if (!pipeline) parameters.add(0, owner);
    try {
      return AppExec.class.getMethod(m.getName(), parameters.toArray(Class<?>[]::new));
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  /** What {@code m}, from {@link #reflected}, takes: a method of the receiver's takes it first. */
  static Object[] arguments(Method m, Object receiver, Object[] args) {
    if (m.getName().equals("startPipeline")) return args;
    if (m.getName().equals("invoke")) return new Object[] {receiver, args[0], args[1]};
    List<Object> all = new ArrayList<>();
    all.add(receiver);
    if (args != null) java.util.Collections.addAll(all, args);
    return all.toArray();
  }

  private static Process start(ProcessBuilder b, InputStream feed, Map<String, String> env) throws IOException {
    List<String> argv = new ArrayList<>(b.command());
    for (String a : argv) java.util.Objects.requireNonNull(a);
    String program = argv.get(0);  // IndexOutOfBoundsException for an empty command, as ProcessBuilder.start
    File dir = b.directory();
    String name = name(program);
    boolean found = name != null && (PROGRAMS.contains(name) || REFUSED.contains(name));
    if (!found || dir != null && !dir.isDirectory()) {
      throw new IOException("Cannot run program \"" + program + "\"" + (dir == null ? "" : " (in directory \"" + dir + "\")")
          + ": error=2, No such file or directory");
    }
    argv.set(0, name);
    // A running instance keeps the log from the first logcat on: from here, not from when the command's thread starts.
    if (argv.stream().anyMatch(a -> a.contains("logcat"))) AdbLog.install();
    Shell shell = new Shell(dir == null ? "/" : deviceName(dir.getAbsolutePath()), env);
    AppProcess p = new AppProcess(waits(argv));

    ProcessBuilder.Redirect from = b.redirectInput(), to = b.redirectOutput(), errors = b.redirectError();
    InputStream in = feed != null ? feed : from.file() != null ? source(shell, from.file())
        : from == ProcessBuilder.Redirect.INHERIT ? InputStream.nullInputStream() : p.stdin.reader;
    OutputStream out = null, err;
    try {
      out = target(shell, to, p.stdout.writer, System.out);
      err = b.redirectErrorStream() ? out : target(shell, errors, p.stderr.writer, System.err);
    } catch (IOException e) {
      // Nothing runs, so nothing else closes what did open.
      if (from.file() != null) in.close();
      if (to.file() != null && out != null) out.close();
      throw e;
    }
    OutputStream output = out;
    // A stream the command does not write to is at its end from the start, and input from elsewhere takes none.
    if (in != p.stdin.reader) p.stdin.discard();
    if (output != p.stdout.writer) p.stdout.close();
    if (err != p.stderr.writer) p.stderr.close();
    p.run(() -> {
      try {
        return shell.run(argv, in, output, err, p);
      } finally {
        if (to.file() != null) output.close();
        if (!b.redirectErrorStream() && errors.file() != null) err.close();
        if (from.file() != null || feed != null) in.close();  // the writer before sees no reader
      }
    });
    return p;
  }

  private static OutputStream target(Shell shell, ProcessBuilder.Redirect r, OutputStream pipe, OutputStream inherited) throws IOException {
    if (r == ProcessBuilder.Redirect.INHERIT) return inherited;
    if (r.file() == null) return pipe;
    File file = redirected(shell, r.file());
    try {
      return new FileOutputStream(file, r.type() == ProcessBuilder.Redirect.Type.APPEND);
    } catch (java.io.FileNotFoundException e) {
      throw cannotOpen(r.file(), e);
    }
  }

  private static InputStream source(Shell shell, File f) throws IOException {
    File file = redirected(shell, f);
    try {
      return new FileInputStream(file);
    } catch (java.io.FileNotFoundException e) {
      throw cannotOpen(f, e);
    }
  }

  /** Java's message would name the host's path. */
  private static IOException cannotOpen(File asked, IOException e) {
    return new java.io.FileNotFoundException(asked + " (" + why(e) + ")");
  }

  private static File redirected(Shell shell, File f) throws IOException {
    if (f.getPath().equals("/dev/null")) return f;
    Path p = shell.file(f.getAbsolutePath());
    if (p == null) throw new IOException(f + ": Permission denied");
    return p.toFile();
  }

  /** The words with a system folder's program named bare, as AdbShell's commands are. */
  static List<String> bare(List<String> words) {
    String name = name(words.get(0));
    if (name == null || name.equals(words.get(0))) return words;
    List<String> out = new ArrayList<>(words);
    out.set(0, name);
    return out;
  }

  /** The program's name: a bare one, or one in the system's folders; null for any other path. */
  private static String name(String program) {
    for (String dir : new String[] {"/system/bin/", "/system/xbin/"}) {
      if (program.startsWith(dir)) return program.substring(dir.length());
    }
    return program.indexOf('/') < 0 ? program : null;
  }

  /** Whether the command may not end by itself. */
  private static boolean waits(List<String> words) {
    List<String> argv = AdbShell.command(words, 0);  // `exec logcat` waits as `logcat` does
    if (argv.isEmpty()) return false;
    List<String> args = argv.subList(1, argv.size());
    String name = name(argv.get(0));
    if (name == null) return false;
    return switch (name) {
      case "sleep", "ping" -> true;
      case "logcat" -> !AdbShell.logcatEnds(args);
      // Its input has no end of its own, and a file of any size goes through the pipe as the reader takes it.
      case "cat", "grep", "env", "nice" -> true;
      case "sh" -> {
        int c = args.indexOf("-c");
        if (c < 0 || c + 1 >= args.size()) yield true;
        try {
          yield AppScript.parse(AppScript.uncommented(args.get(c + 1))).stream().anyMatch(AppExec::waits);
        } catch (AppScript.Refused e) {
          yield false;  // it says so and ends
        }
      }
      default -> false;
    };
  }

  /** {@link #waits(List)} of a command as written: a program named by a variable may be any. */
  private static boolean waits(AppScript.Command command) {
    List<String> words = new ArrayList<>();
    for (String raw : command.words) {
      if (words.isEmpty() && (AppScript.assignment(raw) || raw.equals("exec"))) continue;
      if (words.isEmpty() && raw.indexOf('$') >= 0) return true;
      words.add(AppScript.literal(AppScript.fields(raw, n -> "", false).get(0)));
    }
    if (words.isEmpty()) return false;
    // A nested shell's script made of variables is only known when it runs: it may be any.
    if ("sh".equals(name(words.get(0))) && command.words.stream().anyMatch(w -> w.indexOf('$') >= 0)) return true;
    return waits(words);
  }

  // ---------------------------------------------------------------- the app's files

  private static Path dataDir() {
    android.app.Application app = (android.app.Application) RuntimeEnvironment.application;
    return app == null ? null : app.getDataDir().toPath();
  }

  private static Path sdcard() {
    return android.os.Environment.getExternalStorageDirectory().toPath();
  }

  private static String under(String path, String root) {
    if (path.equals(root)) return "";
    return path.startsWith(root + "/") ? path.substring(root.length()) : null;
  }

  /** A device path or a host path of the app's own folders (what getFilesDir gives it), as the device names it. */
  static String deviceName(String path) {
    String p = AdbShell.Paths.normalize(path, "/");
    String pkg = AdbShell.pkg();
    String data = "/data/data/" + pkg, sd = DevicePaths.ROOT;
    List<String[]> names = new ArrayList<>();
    Path host = dataDir();
    if (host != null) names.add(new String[] {host.toString(), data});
    names.add(new String[] {sdcard().toString(), sd});
    for (String alias : new String[] {"/sdcard", "/storage/self/primary", "/mnt/sdcard"}) names.add(new String[] {alias, sd});
    names.add(new String[] {"/data/user/0/" + pkg, data});
    for (String[] n : names) {
      String rest = under(p, n[0]);
      if (rest != null) return n[1] + rest;
    }
    return p;
  }

  // ---------------------------------------------------------------- the app's shell

  /** What a command line's commands may do with the app's rights; {@link AdbShell} asks before it runs each one. */
  static final class Shell {
    private final String start;
    private AdbShell shell;
    private InputStream in;
    private OutputStream out;
    private OutputStream err;
    private AppProcess process;
    private int exit;
    private int last;  // $?
    private final Map<String, String> variables;
    private final Set<String> exported;

    private Shell(String cwd, Map<String, String> env) {
      start = cwd;
      variables = new LinkedHashMap<>(env);
      exported = new LinkedHashSet<>(env.keySet());
    }

    /** A copy of the exported variables: what a program or a child shell starts with. */
    Map<String, String> environment() {
      Map<String, String> env = new LinkedHashMap<>();
      for (String k : exported) {
        if (variables.containsKey(k)) env.put(k, variables.get(k));
      }
      return env;
    }

    String cwd() {
      return shell.cwd();
    }

    OutputStream out() {
      return out;
    }

    boolean killed() {
      return process.killed;
    }

    /** What a destroyed process closes, so that a call blocked on it returns. */
    void hold(Closeable c) throws IOException {
      process.held.add(c);
      if (process.killed) c.close();
    }

    void release(Closeable c) {
      process.held.remove(c);
    }

    private void open(InputStream in, OutputStream out, OutputStream err, AppProcess process) {
      this.in = in;
      this.out = out;
      this.err = err;
      this.process = process;
      shell = new AdbShell(out, in, () -> process.killed).forApp(this, start);
    }

    private int run(List<String> argv, InputStream in, OutputStream out, OutputStream err, AppProcess process) throws Exception {
      open(in, out, err, process);
      int status = shell.command(argv);
      return status == AdbShell.EXIT ? exit : status;
    }

    /** The host file of a path the app names, null outside its own data and the shared storage. */
    Path file(String path) throws IOException {
      return file(path, shell == null ? start : shell.cwd());
    }

    Path file(String path, String cwd) throws IOException {
      String dev = deviceName(AdbShell.Paths.normalize(path, cwd));
      Path data = dataDir(), sd = sdcard();
      String rest = under(dev, "/data/data/" + AdbShell.pkg());
      Path file = rest != null && data != null ? Path.of(data + rest) : null;
      if (file == null && (rest = under(dev, DevicePaths.ROOT)) != null) file = Path.of(sd + rest);
      if (file == null) return null;
      // A link in the app's folders that leaves them.
      Path there = file;
      while (there != null && !Files.exists(there, LinkOption.NOFOLLOW_LINKS)) there = there.getParent();
      if (there == null || !Files.exists(there)) return null;
      Path real = there.toRealPath();
      boolean own = data != null && Files.exists(data) && real.startsWith(data.toRealPath());
      return own || Files.exists(sd) && real.startsWith(sd.toRealPath()) ? file : null;
    }

    /** Why a path is not there for the app. */
    String missing(String path) {
      return missing(path, shell.cwd());
    }

    private String missing(String path, String cwd) {
      String dev = deviceName(AdbShell.Paths.normalize(path, cwd));
      return dev.equals("/") || under(dev, "/data") != null || under(dev, "/storage") != null || under(dev, "/mnt") != null
          ? "Permission denied" : "No such file or directory";
    }

    /** The command's status, or null for AdbShell to run it as it does adb's. */
    Integer command(List<String> a) throws Exception {
      if (process.killed) return AdbShell.EXIT;
      out = shell.output();  // the command's redirection
      String cmd = name(a.get(0));
      List<String> args = a.subList(1, a.size());
      if (cmd != null && REFUSED.contains(cmd)) {
        return error("java.lang.SecurityException: Permission Denial: " + cmd + " is not allowed from an app", 255);
      }
      switch (cmd == null ? "" : cmd) {
        case "export", "true", ":", "set", "umask", "unset", "false", "echo", "log", "pidof", "ps", "pwd", "sleep", "uname" -> {
          return null;
        }
        case "logcat" -> {
          // The app's log is the whole of this process's, which adb's logcat reads too: an app's -c leaves it.
          List<String> options = LogcatOptions.options(args);
          return options.contains("-c") || options.contains("--clear") ? 0 : null;
        }
        case "ping" -> {
          return AppPrograms.ping(this, args);
        }
        case "df" -> {
          return AppPrograms.df(this, args);
        }
        case "date" -> {
          return AppPrograms.date(this, args);
        }
        case "env" -> {
          return AppPrograms.env(this, args);
        }
        case "printenv" -> {
          return AppPrograms.printenv(this, args);
        }
        case "nice" -> {
          return AppPrograms.nice(this, args);
        }
        case "grep" -> {
          return AppPrograms.grep(this, args);
        }
        case "chmod" -> {
          return AppPrograms.chmod(this, args);
        }
        case "exit" -> {
          exit = args.isEmpty() ? last : number(args.get(0));
          return AdbShell.EXIT;
        }
        case "id" -> {
          return id(args);
        }
        case "whoami" -> {
          return print(user() + "\n");
        }
        case "hostname" -> {
          return print("localhost\n");
        }
        case "getprop" -> {
          return getprop(args);
        }
        case "settings" -> {
          if (args.contains("put") || args.contains("delete") || args.contains("reset")) {
            return error("java.lang.SecurityException: Permission Denial: writing settings is not allowed from an app", 255);
          }
          return RuntimeEnvironment.application == null ? error("settings: not ready", 1) : null;
        }
        case "pm" -> {
          return pm(args);
        }
        case "which" -> {
          int status = 0;
          for (String f : args) {
            if (PROGRAMS.contains(f) || REFUSED.contains(f)) print("/system/bin/" + f + "\n");
            else status = 1;
          }
          return status;
        }
        case "sh" -> {
          return sh(args);
        }
        case "cd" -> {
          String to = args.isEmpty() ? "/" : args.get(0);
          Path p = file(to, shell.cwd());
          if (!to.equals("/") && (p == null || !Files.isDirectory(p))) {
            return error("cd: " + to + ": " + missing(to, shell.cwd()), 1);
          }
          shell.cd(deviceName(AdbShell.Paths.normalize(to, shell.cwd())));
          return 0;
        }
        case "ls" -> {
          return ls(args);
        }
        case "cat" -> {
          return cat(args);
        }
        case "rm", "mkdir", "touch" -> {
          return change(cmd, args);
        }
        default -> {
          return error("/system/bin/sh: " + a.get(0) + ": inaccessible or not found", 127);
        }
      }
    }

    int print(String s) throws IOException {
      out.write(s.getBytes(StandardCharsets.UTF_8));
      return 0;
    }

    int error(String s, int status) throws IOException {
      err.write((s + "\n").getBytes(StandardCharsets.UTF_8));
      return status;
    }

    InputStream input() {
      return in;
    }

    void input(InputStream from) {
      in = from;
    }

    OutputStream errors() {
      return err;
    }

    void errors(OutputStream to) {
      err = to;
    }

    /** A message of the shell itself (AdbShell), on the error stream. */
    void complain(String s) throws IOException {
      error(s, 1);
    }

    private static int number(String s) {
      try {
        return Integer.parseInt(s) & 255;
      } catch (NumberFormatException e) {
        return 2;
      }
    }

    private static String user() {
      int uid = android.os.Process.myUid();
      return "u" + uid / 100000 + "_a" + (uid % 100000 - 10000);
    }

    private int id(List<String> args) throws IOException {
      int uid = android.os.Process.myUid(), n = uid % 100000 - 10000;
      String user = user();
      // Short options come one by one or bundled (`id -un`).
      String flags = args.stream().filter(a -> a.startsWith("-")).map(a -> a.substring(1)).reduce("", String::concat);
      boolean names = flags.contains("n");
      if (flags.contains("G")) {
        return print((names ? user + " inet everybody " + user + "_cache all_a" + n
            : uid + " 3003 9997 " + (20000 + n) + " " + (50000 + n)) + "\n");
      }
      if (flags.contains("u") || flags.contains("g")) return print((names ? user : String.valueOf(uid)) + "\n");
      String self = uid + "(" + user + ")";
      return print("uid=" + self + " gid=" + self + " groups=" + self + ",3003(inet),9997(everybody),"
          + (20000 + n) + "(" + user + "_cache)," + (50000 + n) + "(all_a" + n + ") context=u:r:untrusted_app:s0\n");
    }

    private int getprop(List<String> args) throws IOException {
      Map<String, String> p = new TreeMap<>(AdbShell.props());
      // What says the device is debuggable is adb shell's. An app reads a retail device's, and what its own Build reads.
      p.put("ro.debuggable", "0");
      p.put("ro.secure", "1");
      p.put("ro.adb.secure", "1");
      DeviceIdentity.asBuild(p);
      // An app may not read the serial number, and what only adb shell shows of an AVD is not the app's.
      p.keySet().removeIf(k -> k.contains("serialno") || k.contains("qemu") || k.equals("service.adb.root"));
      if ("ranchu".equals(p.get("ro.hardware"))) p.put("ro.hardware", "apksim");
      if (args.isEmpty()) {
        for (Map.Entry<String, String> e : p.entrySet()) print("[" + e.getKey() + "]: [" + e.getValue() + "]\n");
        return 0;
      }
      return print(p.getOrDefault(args.get(0), args.size() > 1 ? args.get(1) : "") + "\n");
    }

    /** Listing and finding packages, with a device's paths for their APKs: the host's would name its user. */
    private Integer pm(List<String> args) throws IOException {
      String own = AdbShell.pkg();
      List<String> all = new ArrayList<>(List.of(own));
      for (Packages.Installed p : Packages.all()) all.add(p.pkg());
      if (args.size() > 1 && args.get(0).equals("path")) {
        String pkg = args.get(args.size() - 1);
        if (!all.contains(pkg)) return 1;
        return print("package:/data/app/" + pkg + "/base.apk\n");
      }
      if (args.size() > 1 && args.get(0).equals("list") && args.get(1).equals("packages")) {
        boolean files = args.contains("-f");
        String filter = null;
        for (int i = 2; i < args.size(); i++) {
          if (args.get(i).equals("--user")) i++;
          else if (!args.get(i).startsWith("-")) filter = args.get(i);
        }
        if (args.contains("-s")) return 0;
        for (String pkg : all) {
          if (filter == null || pkg.contains(filter)) print("package:" + (files ? "/data/app/" + pkg + "/base.apk=" : "") + pkg + "\n");
        }
        return 0;
      }
      if (args.size() > 1 && args.get(0).equals("list") && args.get(1).matches("features|libraries|users")) return null;
      return error("java.lang.SecurityException: Permission Denial: pm " + String.join(" ", args) + " is not allowed from an app", 255);
    }

    private int sh(List<String> args) throws Exception {
      Shell child = new Shell(shell.cwd(), environment());
      int c = args.indexOf("-c");
      if (c >= 0) {
        if (c + 1 >= args.size()) return error("/system/bin/sh: -c requires an argument", 2);
        return child.lines(args.get(c + 1), in, out, err, process);
      }
      String script = args.stream().filter(s -> !s.startsWith("-")).findFirst().orElse(null);
      if (script != null) {
        Path p = file(script, shell.cwd());
        if (p == null || !Files.isRegularFile(p)) return error("/system/bin/sh: " + script + ": " + missing(script, shell.cwd()), 127);
        return child.lines(Files.readString(p), in, out, err, process);
      }
      return child.lines(null, in, out, err, process);
    }

    /** Runs a script, or with none the lines of the input until it ends or says exit. */
    private int lines(String script, InputStream in, OutputStream out, OutputStream err, AppProcess process) throws Exception {
      open(in, out, err, process);
      if (script != null) {
        int status = script(script);
        return status == AdbShell.EXIT ? exit : status;
      }
      int status = 0;
      ByteArrayOutputStream line = new ByteArrayOutputStream();
      while (!process.killed) {
        int b = in.read();
        if (process.killed) break;  // destroy ends the input: a line half written does not run
        if (b != '\n' && b >= 0) {
          line.write(b);
          continue;
        }
        String text = line.toString(StandardCharsets.UTF_8);
        line.reset();
        // A line with no command (the end of the input, a blank one) leaves the last status.
        if (commands(text)) status = script(text);
        if (status == AdbShell.EXIT) return exit;
        out.flush();
        if (b < 0) break;
      }
      return status;
    }

    private static boolean commands(String text) {
      try {
        return !AppScript.parse(AppScript.uncommented(text)).isEmpty();
      } catch (AppScript.Refused e) {
        return true;
      }
    }

    private int script(String text) throws Exception {
      List<AppScript.Command> all;
      try {
        all = AppScript.parse(AppScript.uncommented(text));
      } catch (AppScript.Refused e) {
        return last = error("/system/bin/sh: " + e.getMessage(), e.status);
      }
      int status = 0;
      for (int i = 0, end; i < all.size(); i = end) {
        end = i + 1;
        while (end < all.size() && all.get(end).after.equals("|")) end++;
        String after = all.get(i).after;
        if (process.killed) return AdbShell.EXIT;
        if (after.equals("&&") && status != 0 || after.equals("||") && status == 0) continue;
        status = end == i + 1 ? one(all.get(i)) : pipeline(all.subList(i, end));
        if (status == AdbShell.EXIT) return status;
        last = status;
      }
      return status;
    }

    private String value(String name) {
      return switch (name) {
        case "?" -> String.valueOf(last);
        case "$" -> String.valueOf(android.os.Process.myPid());
        case "PWD" -> variables.containsKey(name) ? variables.get(name) : shell.cwd();  // where this command runs
        default -> variables.get(name);
      };
    }

    /** A word as one string: an assignment's value, a redirection's file. */
    private String word(String raw) {
      return AppScript.literal(AppScript.fields(raw, this::value, false).get(0));
    }

    /** One command: its words expanded, its assignments made, then run. */
    private int one(AppScript.Command c) throws Exception {
      int n = 0;
      while (n < c.words.size() && AppScript.assignment(c.words.get(n))) n++;
      Map<String, String> assigned = new LinkedHashMap<>();
      for (String raw : c.words.subList(0, n)) {
        int eq = raw.indexOf('=');
        // An assignment sees those before it; the command's words below do not.
        String value = AppScript.literal(AppScript.fields(raw.substring(eq + 1),
            name -> assigned.containsKey(name) ? assigned.get(name) : value(name), false).get(0));
        assigned.put(raw.substring(0, eq), value);
      }
      List<String> words = new ArrayList<>();
      for (String raw : c.words.subList(n, c.words.size())) {
        boolean whole = !words.isEmpty() && words.get(0).equals("export") && AppScript.assignment(raw);
        if (whole) words.add(word(raw));
        else for (String field : AppScript.fields(raw, this::value, true)) glob(field, words);
      }
      List<AdbShell.Redirect> redirects = new ArrayList<>();
      for (AppScript.Redirect r : c.redirects) {
        redirects.add(new AdbShell.Redirect(r.fd(), r.path() == null ? null : word(r.path()), r.append(), r.copy()));
      }
      if (words.isEmpty()) {
        variables.putAll(assigned);
        return shell.appCommand(words, redirects);
      }
      Map<String, String> saved = new LinkedHashMap<>(variables);
      Set<String> savedExports = new LinkedHashSet<>(exported);
      variables.putAll(assigned);
      exported.addAll(assigned.keySet());
      String first = words.get(0);
      if (first.equals("export") || first.equals("unset")) {
        for (String a : words.subList(1, words.size())) {
          int eq = a.indexOf('=');
          String key = eq < 0 ? a : a.substring(0, eq);
          if (first.equals("unset")) {
            variables.remove(key);
            exported.remove(key);
          } else if (!key.startsWith("-")) {
            if (eq >= 0) variables.put(key, a.substring(eq + 1));
            exported.add(key);
          }
        }
        return shell.appCommand(List.of("true"), redirects);
      }
      try {
        return shell.appCommand(words, redirects);
      } finally {
        if (n > 0) {
          // What stood before the command was for it alone.
          variables.clear();
          variables.putAll(saved);
          exported.clear();
          exported.addAll(savedExports);
        }
      }
    }

    /** The files an unquoted pattern names, among what the app may list; the word as written where it names none. */
    private void glob(String field, List<String> words) throws IOException {
      String[] segments = segments(field);
      if (java.util.Arrays.stream(segments).allMatch(s -> AppScript.pattern(s) == null)) {
        words.add(AppScript.literal(field));
        return;
      }
      List<String> found = List.of("");
      for (int i = 0; i < segments.length && !found.isEmpty(); i++) {
        java.util.regex.Pattern pattern = AppScript.pattern(segments[i]);
        List<String> next = new ArrayList<>();
        for (String prefix : found) {
          String before = i == 0 ? "" : prefix + "/";
          if (pattern == null) {
            next.add(before + AppScript.literal(segments[i]));
            continue;
          }
          Path dir = file(i == 0 ? "." : prefix.isEmpty() ? "/" : prefix, shell.cwd());
          if (dir == null || !Files.isDirectory(dir)) continue;
          boolean hidden = segments[i].startsWith(".") || segments[i].startsWith("\\.");
          try (var s = Files.list(dir)) {
            s.map(p -> p.getFileName().toString()).filter(f -> (hidden || !f.startsWith(".")) && pattern.matcher(f).matches())
                .sorted().forEach(f -> next.add(before + f));
          } catch (java.nio.file.AccessDeniedException e) {
            // nothing of it then
          }
        }
        found = next;
      }
      int before = words.size();
      for (String path : found) {
        Path p = file(path, shell.cwd());
        if (p != null && Files.exists(p, LinkOption.NOFOLLOW_LINKS)) words.add(path);
      }
      if (words.size() == before) words.add(AppScript.literal(field));
    }

    /** The path's segments. A slash that was quoted keeps its mark no longer: it separates them all the same. */
    private static String[] segments(String field) {
      List<String> all = new ArrayList<>();
      StringBuilder one = new StringBuilder();
      for (int i = 0; i < field.length(); i++) {
        char c = field.charAt(i);
        if (c == '\\' && i + 1 < field.length()) {
          char next = field.charAt(++i);
          if (next != '/') {
            one.append(c).append(next);
            continue;
          }
          c = next;
        }
        if (c == '/') {
          all.add(one.toString());
          one.setLength(0);
        } else {
          one.append(c);
        }
      }
      all.add(one.toString());
      return all.toArray(String[]::new);
    }

    /** A subshell for a pipeline's command: what it sets and where it goes stays its own. */
    private Shell child() {
      Shell child = new Shell(shell.cwd(), variables);
      child.exported.clear();
      child.exported.addAll(exported);
      child.last = last;
      return child;
    }

    private int stage(AppScript.Command c, InputStream in, OutputStream out, OutputStream err, AppProcess process) throws Exception {
      open(in, out, err, process);
      int status = one(c);
      out.flush();
      return status == AdbShell.EXIT ? exit : status;
    }

    /**
     * {@code a | b}: the status is the last command's. Commands that all end by themselves run one after the other on
     * this thread, which may be the main one; any that waits makes each a thread, joined by a device's pipe.
     */
    private int pipeline(List<AppScript.Command> stages) throws Exception {
      int count = stages.size();
      InputStream from = in;
      OutputStream to = shell.output();
      if (stages.stream().noneMatch(AppExec::waits)) {
        int status = 0;
        for (int i = 0; i < count; i++) {
          ByteArrayOutputStream held = i < count - 1 ? new ByteArrayOutputStream() : null;
          status = child().stage(stages.get(i), from, held != null ? held : to, err, process);
          if (held != null) from = new java.io.ByteArrayInputStream(held.toByteArray());
        }
        return status;
      }
      int[] status = new int[count];
      Thread[] threads = new Thread[count];
      List<Pipe> pipes = new ArrayList<>();
      for (int i = 0; i < count; i++) {
        AppScript.Command c = stages.get(i);
        Shell child = child();
        Pipe pipe = i < count - 1 ? new Pipe(PIPE) : null;
        InputStream source = from;
        OutputStream target = pipe != null ? pipe.writer : to, errors = err;
        int n = i;
        threads[i] = new Thread(() -> {
          status[n] = 1;
          try {
            status[n] = child.stage(c, source, target, errors, process);
          } catch (InterruptedException e) {
            status[n] = 143;
          } catch (Crashes.AppCrash crash) {
            throw crash;
          } catch (Exception e) {
            if (pipe != null && pipe.broken()) {
              status[n] = 141;  // SIGPIPE
            } else if (!process.killed) {
              try {
                errors.write(("/system/bin/sh: " + (e instanceof IOException io ? why(io) : e.getClass().getSimpleName()) + "\n")
                    .getBytes(StandardCharsets.UTF_8));
              } catch (IOException ignored) {
                // the reader has closed it
              }
            }
          } finally {
            if (pipe != null) pipe.close();
            if (n > 0) pipes.get(n - 1).closeReader();
          }
        }, "apksim-app-exec");
        threads[i].setDaemon(true);
        if (pipe != null) {
          pipes.add(pipe);
          from = pipe.reader;
        }
      }
      for (Thread t : threads) t.start();
      try {
        for (Thread t : threads) t.join();
      } catch (InterruptedException e) {
        for (Thread t : threads) t.interrupt();
        for (Pipe p : pipes) p.discard();
        throw e;
      }
      return status[count - 1];
    }

    /** A program {@code env} starts, with that environment. */
    int spawn(Map<String, String> env, List<String> words) throws Exception {
      String name = name(words.get(0));
      if (name == null || !PROGRAMS.contains(name) && !REFUSED.contains(name)) {
        return error("env: exec " + words.get(0) + ": No such file or directory", 127);
      }
      Shell child = new Shell(shell.cwd(), env);
      child.open(in, out, err, process);
      int status = child.shell.appCommand(words, List.of());
      return status == AdbShell.EXIT ? child.exit : status;
    }

    /** The host file a program reads at {@code path}, the process's own /proc included. */
    Path readable(String path) throws IOException {
      String dev = AdbShell.Paths.normalize(path, shell.cwd());
      // The process's own /proc, which DevicePaths answers on a Mac; a Linux host's /proc would be the host's.
      return dev.startsWith("/proc/") && DevicePaths.servesProc() ? Path.of(dev) : file(path, shell.cwd());
    }

    private int ls(List<String> args) throws IOException {
      boolean longForm = false, all = false, self = false;
      List<String> paths = new ArrayList<>();
      for (String o : args) {
        if (o.startsWith("-") && o.length() > 1) {
          longForm |= o.contains("l");
          all |= o.contains("a");
          self |= o.contains("d");
        } else {
          paths.add(o);
        }
      }
      if (paths.isEmpty()) paths.add(shell.cwd());
      int status = 0;
      for (String path : paths) {
        Path p = file(path, shell.cwd());
        if (p == null || !Files.exists(p)) {
          status = error("ls: " + path + ": " + missing(path, shell.cwd()), 1);
          continue;
        }
        boolean folder = Files.isDirectory(p) && !self;
        if (folder && paths.size() > 1) print(path + ":\n");
        List<Path> entries = List.of(p);
        if (folder) {
          try (var s = Files.list(p)) {
            entries = s.sorted().toList();
          } catch (IOException e) {
            status = error("ls: " + path + ": " + why(e), 1);
            continue;
          }
        }
        for (Path e : entries) {
          String n = folder ? e.getFileName().toString() : path;
          if (folder && !all && n.startsWith(".")) continue;
          if (longForm) {
            boolean d = Files.isDirectory(e);
            String when = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm")
                .format(new java.util.Date(Files.getLastModifiedTime(e, LinkOption.NOFOLLOW_LINKS).toMillis()));
            print(String.format("%s 1 %s %s %8d %s %s%n", d ? "drwx------" : "-rw-------", user(), user(),
                d ? 4096 : Files.exists(e) ? Files.size(e) : 0, when, n));
          } else {
            print(n + "\n");
          }
        }
      }
      return status;
    }

    private int cat(List<String> args) throws IOException {
      List<String> files = args.stream().filter(a -> !a.startsWith("-") || a.equals("-")).toList();
      if (files.isEmpty()) files = List.of("-");
      int status = 0;
      for (String f : files) {
        if (f.equals("-")) {
          byte[] buffer = new byte[8192];
          for (int n; (n = in.read(buffer)) >= 0; ) {
            out.write(buffer, 0, n);
            out.flush();
          }
          continue;
        }
        Path p = readable(f);
        if (AdbShell.Paths.normalize(f, shell.cwd()).equals("/dev/null")) continue;
        if (p != null && Files.isDirectory(p)) {
          status = error("cat: " + f + ": Is a directory", 1);
          continue;
        }
        if (p == null) {
          status = error("cat: " + f + ": " + missing(f, shell.cwd()), 1);
          continue;
        }
        try (InputStream s = new FileInputStream(p.toFile())) {
          s.transferTo(out);
        } catch (java.io.FileNotFoundException e) {
          status = error("cat: " + f + ": " + (Files.exists(p) ? "Permission denied" : missing(f, shell.cwd())), 1);
        }
      }
      return status;
    }

    /** rm -r: links are removed, not followed, and the first thing that stays is the failure. */
    private static void delete(Path tree) throws IOException {
      Files.walkFileTree(tree, new SimpleFileVisitor<>() {
        @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
          Files.delete(f);
          return FileVisitResult.CONTINUE;
        }

        @Override public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
          if (e != null) throw e;
          Files.delete(d);
          return FileVisitResult.CONTINUE;
        }
      });
    }

    private int change(String cmd, List<String> args) throws IOException {
      boolean recursive = args.stream().anyMatch(a -> a.startsWith("-") && (a.contains("r") || a.contains("R")));
      boolean force = args.stream().anyMatch(a -> a.startsWith("-") && a.contains("f"));
      boolean parents = args.contains("-p");
      int status = 0;
      for (String f : args) {
        if (f.startsWith("-")) continue;
        Path p = file(f, shell.cwd());
        try {
          if (p == null) throw new IOException(missing(f, shell.cwd()));
          switch (cmd) {
            case "mkdir" -> {
              if (parents) Files.createDirectories(p);
              else Files.createDirectory(p);
            }
            case "touch" -> {
              if (Files.exists(p)) Files.setLastModifiedTime(p, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
              else Files.createFile(p);
            }
            default -> {
              if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
                if (!force) throw new IOException("No such file or directory");
              } else if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                if (!recursive) throw new IOException("Is a directory");
                delete(p);
              } else {
                Files.delete(p);
              }
            }
          }
        } catch (IOException e) {
          status = error(cmd + ": " + f + ": " + why(e), 1);
        }
      }
      return status;
    }
  }

  /** What a shell says of a failure. Java's own message is the host's path, which the app must not read. */
  static String why(IOException e) {
    if (e instanceof java.nio.file.AccessDeniedException) return "Permission denied";
    if (e instanceof java.nio.file.FileAlreadyExistsException) return "File exists";
    if (e instanceof java.nio.file.NoSuchFileException || e instanceof java.io.FileNotFoundException) {
      return "No such file or directory";
    }
    if (e instanceof java.nio.file.DirectoryNotEmptyException) return "Directory not empty";
    if (e instanceof java.nio.file.FileSystemException f) return f.getReason() != null ? f.getReason() : "I/O error";
    return e.getMessage();
  }

  // ---------------------------------------------------------------- the process

  private interface Body {
    int run() throws Exception;
  }

  private static final class AppProcess extends Process {
    private final boolean waits;
    final Pipe stdin, stdout, stderr;
    private final CountDownLatch done = new CountDownLatch(1);
    volatile boolean killed;
    final Set<Closeable> held = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private int status;
    private boolean ended;
    private Thread thread;

    AppProcess(boolean waits) {
      this.waits = waits;
      // A command that has run before anybody reads holds all it printed.
      int size = waits ? PIPE : Integer.MAX_VALUE;
      stdin = new Pipe(size);
      stdout = new Pipe(size);
      stderr = new Pipe(size);
      if (!waits) stdin.discard();
    }

    void run(Body body) {
      Runnable r = () -> {
        int s = 1;
        try {
          s = body.run();
        } catch (InterruptedException e) {
          if (!waits) Thread.currentThread().interrupt();  // the caller's
          s = 143;
        } catch (Crashes.AppCrash crash) {
          throw crash;
        } catch (Exception e) {
          if (stdout.broken()) {
            s = 141;  // SIGPIPE: nobody reads any more
          } else if (!killed) {
            // Never the exception's own text, which may name a path of the host's.
            String what = e instanceof IOException io ? why(io) : e.getClass().getSimpleName();
            byte[] message = ("/system/bin/sh: " + what + "\n").getBytes(StandardCharsets.UTF_8);
            try {
              stderr.writer.write(message);
            } catch (IOException ignored) {
              // the reader has closed it
            }
          }
        } finally {
          end(s);
        }
      };
      if (waits) {
        thread = new Thread(r, "apksim-app-exec");
        thread.setDaemon(true);
        thread.start();
      } else {
        r.run();
      }
    }

    private synchronized void end(int s) {
      if (ended) return;
      ended = true;
      status = s;
      stdin.discard();
      stdout.close();
      stderr.close();
      done.countDown();
    }

    private void kill(int signal) {
      synchronized (this) {
        if (ended) return;
        killed = true;
      }
      end(128 + signal);
      for (Closeable c : held) {
        try {
          c.close();
        } catch (IOException ignored) {
          // it is going away anyway
        }
      }
      if (thread != null) thread.interrupt();
    }

    @Override public OutputStream getOutputStream() { return stdin.writer; }
    @Override public InputStream getInputStream() { return stdout.reader; }
    @Override public InputStream getErrorStream() { return stderr.reader; }

    @Override
    public int waitFor() throws InterruptedException {
      done.await();
      return exitValue();
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
      return done.await(timeout, unit);
    }

    @Override
    public synchronized int exitValue() {
      if (!ended) throw new IllegalThreadStateException("process hasn't exited");
      return status;
    }

    @Override
    public synchronized boolean isAlive() {
      return !ended;
    }

    @Override
    public void destroy() {
      kill(15);
    }

    @Override
    public Process destroyForcibly() {
      kill(9);
      return this;
    }
  }

  /** One of the process's three streams: a writer waits while it is full, a reader while it is empty. */
  private static final class Pipe {
    private final int size;
    private final ArrayDeque<byte[]> chunks = new ArrayDeque<>();
    private int head;  // read of the first chunk
    private int held;
    private boolean closed;  // no more will be written
    private boolean dropped;  // what is written goes nowhere
    private boolean broken;  // the reader closed it

    Pipe(int size) {
      this.size = size;
    }

    synchronized boolean broken() {
      return broken;
    }

    synchronized void closeReader() {
      broken = !closed;
      closed = true;
      chunks.clear();
      held = head = 0;
      notifyAll();
    }

    synchronized void close() {
      closed = true;
      notifyAll();
    }

    synchronized void discard() {
      dropped = true;
      closed = true;
      chunks.clear();
      held = head = 0;
      notifyAll();
    }

    private synchronized void write(byte[] b, int off, int len) throws IOException {
      while (!closed && held >= size) await();
      if (dropped) return;
      if (closed) throw new IOException("Stream closed");
      if (len == 0) return;
      chunks.add(java.util.Arrays.copyOfRange(b, off, off + len));
      held += len;
      notifyAll();
    }

    private synchronized int read(byte[] b, int off, int len) throws IOException {
      java.util.Objects.checkFromIndexSize(off, len, b.length);
      if (len == 0) return 0;
      while (held == 0 && !closed) await();
      if (held == 0) return -1;
      byte[] first = chunks.peek();
      int n = Math.min(len, first.length - head);
      System.arraycopy(first, head, b, off, n);
      head += n;
      held -= n;
      if (head == first.length) {
        chunks.remove();
        head = 0;
      }
      notifyAll();
      return n;
    }

    private void await() throws java.io.InterruptedIOException {
      try {
        wait();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new java.io.InterruptedIOException();
      }
    }

    final OutputStream writer = new OutputStream() {
      @Override
      public void write(int b) throws IOException {
        Pipe.this.write(new byte[] {(byte) b}, 0, 1);
      }

      @Override
      public void write(byte[] b, int off, int len) throws IOException {
        Pipe.this.write(b, off, len);
      }

      @Override
      public void flush() throws IOException {
        // How a command that has nothing to say notices it was ended (logcat).
        synchronized (Pipe.this) {
          if (closed && !dropped) throw new IOException("Stream closed");
        }
      }

      @Override
      public void close() {
        Pipe.this.close();
      }
    };

    final InputStream reader = new InputStream() {
      @Override
      public int read() throws IOException {
        byte[] one = new byte[1];
        return Pipe.this.read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
      }

      @Override
      public int read(byte[] b, int off, int len) throws IOException {
        return Pipe.this.read(b, off, len);
      }

      @Override
      public int available() {
        synchronized (Pipe.this) {
          return held;
        }
      }

      @Override
      public void close() {
        closeReader();
      }
    };
  }
}
