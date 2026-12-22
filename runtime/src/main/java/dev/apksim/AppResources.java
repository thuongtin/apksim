package dev.apksim;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;

/**
 * Java resources as app code asks for them ({@code Class.getResource}, {@code ClassLoader.getResources} and the others:
 * the translator sends the calls here). The app's classes are on the JVM's own class path, after the runtime's jars, so
 * the JVM finds the framework's {@code AndroidManifest.xml} before the app's, and names a file of the APK by an
 * {@code apksim:} URL. On a device the app's loader has the APKs alone, and answers
 * {@code jar:file:/data/app/.../base.apk!/AndroidManifest.xml}, which some code cuts the APK's path out of.
 */
public final class AppResources {
  private AppResources() {}

  private static final ClassLoader SYSTEM = ClassLoader.getSystemClassLoader();

  /** The platform's loaders that ask their parent first, as ClassLoader does. */
  private static final Set<String> PARENT_FIRST = Set.of("dalvik.system.BaseDexClassLoader", "dalvik.system.PathClassLoader",
      "dalvik.system.DexClassLoader", "dalvik.system.InMemoryDexClassLoader");

  public static URL getResource(Class<?> c, String name) {
    URL own = ofApp(c) ? AppClasses.resource(resolve(c, name)) : null;
    return own != null ? own : c.getResource(name);
  }

  public static InputStream getResourceAsStream(Class<?> c, String name) {
    InputStream own = ofApp(c) ? AppClasses.resourceAsStream(resolve(c, name)) : null;
    return own != null ? own : c.getResourceAsStream(name);
  }

  public static URL getResource(ClassLoader l, String name) {
    URL own = asksApp(l) ? AppClasses.resource(name) : null;
    return own != null ? own : l.getResource(name);
  }

  public static InputStream getResourceAsStream(ClassLoader l, String name) {
    InputStream own = asksApp(l) ? AppClasses.resourceAsStream(name) : null;
    return own != null ? own : l.getResourceAsStream(name);
  }

  /** The APKs' files by their own URLs and first, then what else the loader finds. */
  public static Enumeration<URL> getResources(ClassLoader l, String name) throws IOException {
    Enumeration<URL> all = l.getResources(name);
    List<URL> own = asksApp(l) ? AppClasses.resources(name) : List.of();
    if (own.isEmpty()) return all;
    List<URL> out = new ArrayList<>(own);
    while (all.hasMoreElements()) {
      URL u = all.nextElement();
      if (!AppClasses.PROTOCOL.equals(u.getProtocol())) out.add(u);
    }
    return Collections.enumeration(out);
  }

  /** Whether the class is one of the app's or the test APK's own: the framework's are the JVM's class path's too. */
  private static boolean ofApp(Class<?> c) {
    while (c.isArray()) c = c.getComponentType();
    return c.getClassLoader() == SYSTEM && AppCallbacks.fromApk(c);
  }

  /** Whether the loader asks the app's before it looks further: it is that one, or a platform's loader below it. */
  private static boolean asksApp(ClassLoader l) {
    while (l != null && !AppLoader.isCurrent(l) && PARENT_FIRST.contains(l.getClass().getName())) l = l.getParent();
    return l != null && (l == SYSTEM || AppLoader.isCurrent(l) || l instanceof SimRunner.FlatLoader);
  }

  /** As Class.getResource names it to its loader: from the root after a '/', else beside the class. */
  private static String resolve(Class<?> c, String name) {
    if (name.startsWith("/")) return name.substring(1);
    while (c.isArray()) c = c.getComponentType();
    String pkg = c.getPackageName();
    return pkg.isEmpty() ? name : pkg.replace('.', '/') + "/" + name;
  }
}
