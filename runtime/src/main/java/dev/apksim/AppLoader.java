package dev.apksim;

import dalvik.system.PathClassLoader;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;

/**
 * The app's class loader as Android code knows it: what {@code Context.getClassLoader()} answers, a
 * {@link PathClassLoader} over the app's APKs. The app's classes themselves are the JVM's application loader's (they are
 * served to its class path, {@link AppClasses}), which is this one's parent, so asking either gives the same class.
 *
 * <p>It is there for code that puts files on the app's own path by reflection: Play Core's SplitCompat, hot-fix
 * libraries, the old MultiDex library. They find {@code pathList} in the Context's loader and set its
 * {@code dexElements} to a longer array. {@link AppClasses} asks {@link #added} for such files whenever the JVM looks
 * for a class of the app's, so one is found through this loader, through {@code Class.forName} and by the app's code
 * that names it, and is defined beside the app's own; a file put ahead of the app's replaces its classes, if the app has
 * not loaded them yet. Likewise {@link #addedLibrary} for native library folders.
 *
 * <p>{@code SomeClass.class.getClassLoader()} answers it too ({@link AppClassLoaders}), and an app may put a loader of its
 * own in this one's place for lookups: as its parent (its {@code parent} field), or among its shared libraries' loaders.
 * On a device every lookup by the app's code then comes to that loader. Here {@link #beyond} asks it for the classes the
 * APKs and the added files lack, and {@link #define} puts what it takes from a DEX file beside the app's own classes.
 */
public final class AppLoader {
  private static final ClassLoader SYSTEM = ClassLoader.getSystemClassLoader();

  /** The app's, once its Context or one of its classes has been asked for it. One for the process, all tests of a run. */
  private static volatile AppLoader current;
  /** The thread making one: the files it opens meanwhile are the app's own APKs (DexLoading), which nothing reads. */
  private static volatile Thread making;

  /** Every one made: more than one only if a test run's APKs change place, and a test may keep the earlier one. */
  private static final java.util.Set<ClassLoader> ALL = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

  private final ClassLoader loader;
  /** What it was made of: its APKs, and the folder of their libraries. */
  private final String path, libraryDir;
  private final Object pathList;
  /** The path's elements as they were made: the app's own. */
  private final Object[] own;
  private final Object ownLibraries;
  /** The elements {@link #added} last answered for. */
  private Object[] seen;
  private volatile Added added;

  /** The file each class ("a/b/C") of an added one came from: the APK may have another class of that name. */
  private static final java.util.Map<String, AppClasses> SERVED = new java.util.concurrent.ConcurrentHashMap<>();

  /** The added file whose class of this name the app's loader has, or null: not from an added one. */
  static AppClasses servedBy(String name) {
    return SERVED.get(name);
  }

  /** The app's loader has the class from this file, which its path need not have (DexFile.loadClass). */
  static void served(String name, AppClasses from) {
    SERVED.put(name, from);
  }

  /** Files an app put on its own path: those ahead of its APKs, and those after them. */
  record Added(List<DexLoading.Opened> first, List<DexLoading.Opened> last, List<Object> elements) {
    /** The class ("a/b/C") from a file ahead of the app's, translated, or null. */
    byte[] first(String name) {
      return translate(first, name);
    }

    byte[] last(String name) {
      return translate(last, name);
    }

    private static byte[] translate(List<DexLoading.Opened> files, String name) {
      for (DexLoading.Opened file : files) {
        AppClasses classes = file.classes(SYSTEM);
        byte[] b = classes == null ? null : classes.translate(name);
        if (b != null) {
          SERVED.putIfAbsent(name, classes);
          return b;
        }
      }
      return null;
    }

    /** A Java resource of these files (a feature split's). */
    InputStream resource(String name) throws IOException {
      for (Object e : elements) {
        try {
          URL url = (URL) Fields.FIND_RESOURCE.invoke(e, name);
          if (url != null) return url.openStream();
        } catch (ReflectiveOperationException x) {
          // as if it had none
        }
      }
      return null;
    }
  }

  private static final class Fields {
    static final Field PATH_LIST = field("dalvik.system.BaseDexClassLoader", "pathList");
    static final Field ELEMENTS = field("dalvik.system.DexPathList", "dexElements");
    static final Field LIBRARIES = field("dalvik.system.DexPathList", "nativeLibraryPathElements");
    static final Field DEX_FILE = field("dalvik.system.DexPathList$Element", "dexFile");
    static final Field INITIALIZED = field("dalvik.system.DexPathList$Element", "initialized");
    static final Field COOKIE = field("dalvik.system.DexFile", "mCookie");
    static final Field LIBRARY_LOADERS = field("dalvik.system.BaseDexClassLoader", "sharedLibraryLoaders");
    static final Field LIBRARY_LOADERS_AFTER = field("dalvik.system.BaseDexClassLoader", "sharedLibraryLoadersAfter");
    static final Method FIND_RESOURCE;

    static {
      try {
        FIND_RESOURCE = Class.forName("dalvik.system.DexPathList$Element", false, SYSTEM).getMethod("findResource", String.class);
        FIND_RESOURCE.setAccessible(true);
      } catch (ReflectiveOperationException e) {
        throw new ExceptionInInitializerError(e);
      }
    }

    private static Field field(String cls, String name) {
      try {
        Field f = Class.forName(cls, false, SYSTEM).getDeclaredField(name);
        f.setAccessible(true);
        return f;
      } catch (ReflectiveOperationException e) {
        throw new ExceptionInInitializerError(e);
      }
    }
  }

  private static String pathOf(android.content.pm.ApplicationInfo app) {
    if (app.splitSourceDirs == null) return app.sourceDir;
    return app.sourceDir + java.io.File.pathSeparator + String.join(java.io.File.pathSeparator, app.splitSourceDirs);
  }

  private AppLoader(android.content.pm.ApplicationInfo app) throws IllegalAccessException {
    ElfLoader.installSystemLibraryPath();
    path = pathOf(app);
    libraryDir = app.nativeLibraryDir;
    synchronized (AppLoader.class) {  // one at a time, as `making` names one thread
      making = Thread.currentThread();
      try {
        loader = new PathClassLoader(path, app.nativeLibraryDir, SYSTEM);
      } finally {
        making = null;
      }
    }
    synchronized (ALL) {
      ALL.add(loader);
    }
    pathList = Fields.PATH_LIST.get(loader);
    own = ((Object[]) Fields.ELEMENTS.get(pathList)).clone();
    ownLibraries = Fields.LIBRARIES.get(pathList);
    seen = own;
    // The parent has the APKs' Java resources already: these elements answer none, so getResources lists each once.
    for (Object e : own) Fields.INITIALIZED.setBoolean(e, true);
  }

  /** Makes one over nothing, in a standby before it waits: the classes of it take 1-2 ms of a launch otherwise. */
  static void warm() throws IllegalAccessException {
    android.content.pm.ApplicationInfo none = new android.content.pm.ApplicationInfo();
    none.sourceDir = none.nativeLibraryDir = "/";
    new AppLoader(none);
  }

  /** The app's loader, made if nothing has asked for it yet; the JVM's while there is no app to make one for. */
  static ClassLoader ofApp() {
    AppLoader a = current;
    if (a != null) return a.loader;
    android.app.LoadedApk apk = AppBinding.boundApk();
    a = apk == null ? null : of(apk);
    return a == null ? SYSTEM : a.loader;
  }

  /** The loader of the app's own package, or null for any other. */
  private static AppLoader of(android.app.LoadedApk apk) {
    android.content.pm.ApplicationInfo app = apk.getApplicationInfo();
    String pkg = System.getProperty("apksim.package");
    if (pkg == null || app == null || app.sourceDir == null || !pkg.equals(apk.getPackageName())) return null;
    synchronized (AppLoader.class) {
      AppLoader a = current;
      // Each test has a LoadedApk of its own; a device's process has one loader, which the app's statics may hold.
      if (a == null || !a.path.equals(pathOf(app)) || !java.util.Objects.equals(a.libraryDir, app.nativeLibraryDir)) {
        try {
          current = a = new AppLoader(app);
        } catch (IllegalAccessException e) {
          throw new IllegalStateException(e);
        }
      }
      return a;
    }
  }

  static boolean isCurrent(ClassLoader loader) {
    AppLoader app = current;
    return app != null && app.loader == loader;
  }

  /** Whether this thread is making the app's loader now. */
  static boolean making() {
    return making == Thread.currentThread();
  }

  /** The files on the app's path that are not its own APKs, or null: nearly always, and then this is a field or two read. */
  static Added added() {
    AppLoader a = current;
    if (a == null) return null;
    try {
      Object[] now = (Object[]) Fields.ELEMENTS.get(a.pathList);
      // (Element by element: an array changed in place is the same array.)
      if (now == null || Arrays.equals(now, a.own)) return null;
      return a.sort(now);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Is another object once the app has put a file on its path, or taken one off: for what is kept of a class that could not be found. */
  public static Object path() {
    return added();
  }

  private synchronized Added sort(Object[] now) throws IllegalAccessException {
    if (added != null && Arrays.equals(now, seen)) return added;
    List<Object> mine = Arrays.asList(own);
    int at = now.length;
    for (int i = 0; i < now.length && at == now.length; i++) if (mine.contains(now[i])) at = i;
    if (at == now.length) at = 0;  // the app's own are gone from it: its classes are still found first
    List<DexLoading.Opened> first = new ArrayList<>(), last = new ArrayList<>();
    List<Object> elements = new ArrayList<>();
    for (int i = 0; i < now.length; i++) {
      if (now[i] == null || mine.contains(now[i])) continue;
      elements.add(now[i]);
      Object dexFile = Fields.DEX_FILE.get(now[i]);
      if (dexFile != null && Fields.COOKIE.get(dexFile) instanceof DexLoading.Opened o) (i < at ? first : last).add(o);
    }
    added = new Added(List.copyOf(first), List.copyOf(last), elements);
    seen = now.clone();
    if (!first.isEmpty()) ReplacedClasses.note(first);
    return added;
  }

  /** Whether a file on the app's path has the class ("a/b/C"): one of its APKs (or the test APK), or one added. */
  static boolean pathHas(String name) {
    if (AppClasses.installedHas(name)) return true;
    Added now = added();
    if (now == null) return false;
    for (List<DexLoading.Opened> files : List.of(now.first, now.last)) {
      for (DexLoading.Opened o : files) {
        AppClasses c = o.classes(SYSTEM);
        if (c != null && c.has(name)) return true;
      }
    }
    return false;
  }

  /** Whether {@code loader} is the app's (or an earlier test's) and the file on its path now: one of its APKs, or one added. */
  static boolean hasOnPath(ClassLoader loader, DexLoading.Opened file) {
    synchronized (ALL) {
      if (!ALL.contains(loader)) return false;
    }
    try {
      for (Object e : (Object[]) Fields.ELEMENTS.get(Fields.PATH_LIST.get(loader))) {
        Object dexFile = e == null ? null : Fields.DEX_FILE.get(e);
        if (dexFile != null && Fields.COOKIE.get(dexFile) == file) return true;
      }
      return false;
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * The files on the app's path, in its order, as their classes for the app's loader, with the app's own files where they
   * stand on that path: after those put in front, before those put behind.
   */
  static List<AppClasses> withAdded(List<AppClasses> own) {
    Added now = added();
    if (now == null) return own;
    List<AppClasses> out = new ArrayList<>();
    addClasses(now.first, out);
    out.addAll(own);
    addClasses(now.last, out);
    return out;
  }

  private static void addClasses(List<DexLoading.Opened> files, List<AppClasses> out) {
    for (DexLoading.Opened o : files) {
      AppClasses c = o.classes(SYSTEM);
      if (c != null) out.add(c);
    }
  }

  /**
   * The classes of a file besides the APKs and {@code asking} that the app's loader has "a/b/C" from, or null: what one
   * of its classes may name. The files on its path in its order, then those classes were taken from ({@link #define})
   * or, once the app has a loader of its own in this one's place, may be.
   */
  static AppClasses addedWith(String name, AppClasses asking) {
    Added now = added();
    if (now != null) {
      for (List<DexLoading.Opened> files : List.of(now.first, now.last)) {
        for (DexLoading.Opened o : files) {
          AppClasses c = o.classes(SYSTEM);
          if (c != null && c != asking && c.has(name)) return c;
        }
      }
    }
    if (!lookups) return null;
    for (AppClasses c : NAMED) if (c != asking && c.has(name)) return c;
    List<DexLoading.Opened> open;
    synchronized (UNCLAIMED) {
      open = List.copyOf(UNCLAIMED);
    }
    for (DexLoading.Opened o : open) {
      AppClasses c = o.classesWith(name, SYSTEM);
      if (c != null && c != asking) return c;
    }
    return null;
  }

  // ---- A loader of the app's in this one's place

  /** Set once an app has named a file for its loader's class, or put a loader in its place: until then nothing below runs. */
  private static volatile boolean lookups;

  /** The files {@link #define} took classes from: they stay, as the app's classes do. */
  private static final List<AppClasses> NAMED = new java.util.concurrent.CopyOnWriteArrayList<>();

  /** Files opened for no loader ({@code DexFile.loadDex}), which the app gives classes of to a loader it names later. */
  private static final java.util.Set<DexLoading.Opened> UNCLAIMED = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

  static void unclaimed(DexLoading.Opened file) {
    synchronized (UNCLAIMED) {
      UNCLAIMED.add(file);
    }
  }

  /** A class ("a/b/C") this thread is finding: taken from a file, or (null) asked of the app's loader. */
  private static final class Lookup {
    final String name;
    final AppClasses from;
    final Lookup outer;
    /** The class's bytes, once a lookup inside this one has defined it. */
    byte[] bytes;

    Lookup(String name, AppClasses from) {
      this.name = name;
      this.from = from;
      outer = LOOKUP.get();
      LOOKUP.set(this);
    }

    void done() {
      if (outer == null) LOOKUP.remove();
      else LOOKUP.set(outer);
    }
  }

  private static final ThreadLocal<Lookup> LOOKUP = new ThreadLocal<>();

  /**
   * {@code DexFile.loadClass(name, loader)} with the app's loader: the class ("a/b/C") from that file, beside the app's
   * own; the one it has already if it does; null if the file has none.
   */
  static Class<?> define(String name, AppClasses from) {
    if (!from.has(name)) return null;
    lookups = true;
    if (!NAMED.contains(from)) {
      synchronized (NAMED) {
        if (!NAMED.contains(from)) NAMED.add(from);
      }
    }
    Lookup mine = new Lookup(name, from);
    try {
      return Class.forName(name.replace('/', '.'), false, SYSTEM);
    } catch (ClassNotFoundException e) {
      return null;
    } finally {
      mine.done();
    }
  }


  /**
   * The JVM looks for the app's class ("a/b/C") while this thread is in {@link #define} for it: its bytes, from that
   * file. When the JVM's own question for that class led there ({@link #beyond}), the class is defined twice, the
   * second time by the JVM's loader with the same bytes, which -XX:+AllowParallelDefineClass answers with the first.
   */
  static byte[] named(String name) {
    if (!lookups) return null;
    for (Lookup l = LOOKUP.get(); l != null; l = l.outer) {
      if (!l.name.equals(name)) continue;
      if (l.from == null) return null;
      byte[] b = l.from.translate(name);
      if (b == null) return null;
      SERVED.put(name, l.from);
      for (Lookup o = l; o != null; o = o.outer) if (o.name.equals(name)) o.bytes = b;
      return b;
    }
    return null;
  }

  /**
   * A class the APKs and the added files lack, from the loader the app has put in this one's place, or null. That one
   * usually asks its parent first, which comes back here: the same question on the same thread finds nothing.
   */
  static byte[] beyond(String name) throws IOException {
    AppLoader a = current;
    List<ClassLoader> others = a == null ? List.of() : a.others();
    if (others.isEmpty()) return null;
    for (Lookup l = LOOKUP.get(); l != null; l = l.outer) if (l.name.equals(name)) return null;
    lookups = true;
    Lookup mine = new Lookup(name, null);
    try {
      for (ClassLoader other : others) {
        a.shareLocks(other);
        try {
          Class<?> c = other.loadClass(name.replace('/', '.'));
          // (One it defined itself is not the app's loader's to give the JVM: only this loader's own callers get it.)
          if (c != null && c.getClassLoader() == SYSTEM) return mine.bytes;
        } catch (ClassNotFoundException e) {
          // the next one's
        }
      }
      return null;
    } finally {
      mine.done();
    }
  }

  /** The loaders this one asks that it was not made with: its parent, then its shared libraries'. */
  private List<ClassLoader> others() {
    try {
      ClassLoader parent = loader.getParent();
      ClassLoader[] before = (ClassLoader[]) Fields.LIBRARY_LOADERS.get(loader);
      ClassLoader[] after = (ClassLoader[]) Fields.LIBRARY_LOADERS_AFTER.get(loader);
      if (parent == SYSTEM && before == null && after == null) return List.of();
      List<ClassLoader> out = new ArrayList<>();
      if (parent != null && parent != SYSTEM) out.add(parent);
      if (before != null) out.addAll(Arrays.asList(before));
      if (after != null) out.addAll(Arrays.asList(after));
      out.removeIf(java.util.Objects::isNull);
      return out;
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Makes a loader lock the JVM's own lock of a class while it loads one, as a loader registered as parallel capable
   * has a lock for each. A JDK loader otherwise locks itself: one thread in it, waiting for the JVM's loader, and one in
   * the JVM's loader, asking it here, would wait for each other. So would two of one class in a loader that has a map of
   * its own, which is replaced for that. ART locks nothing.
   */
  private void shareLocks(ClassLoader other) {
    if (LOCKS == null) return;
    try {
      Object locks = LOCKS.get(SYSTEM);
      if (LOCKS.get(loader) == null) LOCKS.set(loader, locks);
      // (The JVM's own loaders, the application's and those above it, ask none of the app's.)
      for (ClassLoader l = other; l != null && l != SYSTEM && l != PLATFORM; l = l.getParent()) {
        if (LOCKS.get(l) != locks) LOCKS.set(l, locks);
      }
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final ClassLoader PLATFORM = ClassLoader.getPlatformClassLoader();
  private static final Field LOCKS = dev.apksim.dex.ArtAccess.hiddenField(ClassLoader.class, "parallelLockMap");

  /** A library from a folder the app put on its own path, or null: not there, or the path is as it was made. */
  static String addedLibrary(String name) {
    AppLoader a = current;
    if (a == null) return null;
    try {
      if (Fields.LIBRARIES.get(a.pathList) == a.ownLibraries) return null;
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
    String file = DexLoading.findLibrary(a.loader, name);
    return file == null || !file.contains("!/") && (inLibraryDir(Path.of(file)) || ElfLoader.inSyslibDir(Path.of(file))) ? null : file;
  }

  /** Whether the file is in the folder the APK's own libraries are extracted to. */
  static boolean inLibraryDir(Path file) {
    try {
      Path parent = file.getParent();
      return parent != null && Files.isDirectory(parent) && Files.isSameFile(parent, ElfLoader.libraryDir());
    } catch (IOException e) {
      return false;
    }
  }

  /** {@code LoadedApk.getClassLoader()}: the app's own package gets this loader, any other Robolectric's answer. */
  @Implements(value = android.app.LoadedApk.class, isInAndroidSdk = false)
  public static class ShadowSimLoadedApk extends org.robolectric.shadows.ShadowLoadedApk {
    @RealObject private android.app.LoadedApk self;
    private volatile AppLoader made;

    @Implementation
    @Override
    public ClassLoader getClassLoader() {
      AppLoader a = made;
      if (a != null) return a.loader;
      ClassLoader system = super.getClassLoader();  // also makes the app's AppComponentFactory, the first time
      a = of(self);
      if (a == null) return system;
      made = a;
      return a.loader;
    }
  }
}
