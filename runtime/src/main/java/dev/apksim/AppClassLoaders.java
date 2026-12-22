package dev.apksim;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;

/**
 * The loader of a class as the app's code knows it (the translator sends the calls here). The app's classes are the
 * JVM's application loader's, which on a device do not exist: there {@code SomeClass.class.getClassLoader()} is the
 * {@code PathClassLoader} that {@code Context.getClassLoader()} answers ({@link AppLoader}), and code casts it to
 * {@code BaseDexClassLoader}, reads its {@code pathList} and compares the two. The framework's and the runtime's classes
 * keep the JVM's answer, as do Byte Buddy, Mockito and Objenesis, which make classes for the JVM they run on.
 */
public final class AppClassLoaders {
  private AppClassLoaders() {}

  private static final ClassLoader SYSTEM = ClassLoader.getSystemClassLoader();

  public static ClassLoader getClassLoader(Class<?> c) {
    ClassLoader l = c.getClassLoader();
    if (l != SYSTEM) return l;
    while (c.isArray()) c = c.getComponentType();
    return AppCallbacks.fromApk(c) || Proxy.isProxyClass(c) ? AppLoader.ofApp() : l;
  }

  /**
   * A proxy in the app's loader is made in the JVM's, beside the app's classes: an interface that is not public has to
   * be in the same loader as its proxy.
   */
  public static Object newProxyInstance(ClassLoader loader, Class<?>[] interfaces, InvocationHandler handler) {
    return Proxy.newProxyInstance(forProxy(loader, interfaces), interfaces, handler);
  }

  @SuppressWarnings("deprecation")
  public static Class<?> getProxyClass(ClassLoader loader, Class<?>... interfaces) {
    return Proxy.getProxyClass(forProxy(loader, interfaces), interfaces);
  }

  private static ClassLoader forProxy(ClassLoader loader, Class<?>[] interfaces) {
    if (loader == null || interfaces == null || !AppLoader.isCurrent(loader)) return loader;
    for (Class<?> i : interfaces) {
      // (One of a loader the app put in its own's place is not the JVM's to see.)
      if (i != null && i.getClassLoader() != SYSTEM && i.getClassLoader() != null
          && i.getClassLoader() != ClassLoader.getPlatformClassLoader()) return loader;
    }
    return SYSTEM;
  }
}
