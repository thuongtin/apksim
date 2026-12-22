package dev.apksim;

import org.robolectric.util.ReflectionHelpers;

/**
 * The app's Application class and what the process is bound to, as a device has them when the first line of the app runs.
 * scripts/relocate-libs.java calls these from Robolectric's {@code AndroidTestEnvironment}, which looked the class up
 * with {@code Class.forName}: that ran its static initializer before the process was bound to the app, had its data
 * folder and knew its package. A protected app's does all its checks there.
 */
public final class AppBinding {
  private AppBinding() {}

  /** {@code Class.forName}, without running the class's static initializer: it runs when the Application is made. */
  public static Class<?> applicationClass(String name) throws ClassNotFoundException {
    return Class.forName(name, false, AppBinding.class.getClassLoader());
  }

  /** The same for a manifest's name, which may leave the package out (Robolectric's ClassNameResolver.resolve). */
  public static Class<?> applicationClass(String packageName, String name) throws ClassNotFoundException {
    if (name.startsWith(".")) return applicationClass(packageName + name);
    return applicationClass(name.contains(".") ? name : packageName + "." + name);
  }

  /**
   * ActivityThread.mBoundApplication.info, which handleBindApplication sets before the app's class loader is made.
   * Robolectric leaves it null; code with no Context yet reads the app's ApplicationInfo from it.
   */
  public static void bound(Object loadedApk) {
    Object data = ReflectionHelpers.getField(android.app.ActivityThread.currentActivityThread(), "mBoundApplication");
    ReflectionHelpers.setField(data, "info", loadedApk);
  }
}
