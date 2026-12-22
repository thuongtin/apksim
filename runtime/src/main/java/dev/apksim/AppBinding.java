package dev.apksim;

import android.content.pm.PackageParser;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowPackageManager;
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

  private static PackageParser.Package installing;

  /** The app's package as Robolectric parsed it, for {@link #bound}. */
  public static void installing(Object parsedPackage) {
    installing = (PackageParser.Package) parsedPackage;
  }

  /** The app's LoadedApk from {@link #bound} on, or null. */
  static android.app.LoadedApk boundApk() {
    android.app.ActivityThread thread = android.app.ActivityThread.currentActivityThread();
    Object data = thread == null ? null : ReflectionHelpers.getField(thread, "mBoundApplication");
    return data == null ? null : ReflectionHelpers.getField(data, "info");
  }

  /**
   * The app's LoadedApk is made, and none of its code has run: the next step makes its AppComponentFactory. The package
   * manager gets the app here (Robolectric added it after that step, so the factory's static initializer and constructor
   * found no such package), and ActivityThread.mBoundApplication.info is set, as handleBindApplication does before the
   * app's class loader is made. Robolectric leaves it null; code with no Context yet reads the app's ApplicationInfo
   * from it.
   */
  public static void bound(Object loadedApk) {
    Object data = ReflectionHelpers.getField(android.app.ActivityThread.currentActivityThread(), "mBoundApplication");
    ReflectionHelpers.setField(data, "info", loadedApk);
    ShadowPackageManager packages = Shadow.extract(RuntimeEnvironment.systemContext.getPackageManager());
    packages.addPackageInternal(installing);
    installing = null;
    AppDataSlot.packageInstalled();
  }
}
