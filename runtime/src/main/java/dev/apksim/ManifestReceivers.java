package dev.apksim;

import android.app.AppComponentFactory;
import android.app.LoadedApk;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.os.Build;
import java.util.concurrent.atomic.AtomicBoolean;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowBroadcastReceiver;
import org.robolectric.util.ReflectionHelpers;

/**
 * The app's manifest receivers, each made when a broadcast reaches it and again for the next one, as
 * {@code ActivityThread.handleReceiver} does. Robolectric makes one object of every {@code <receiver>} before
 * {@code Application.onCreate} and keeps it: a receiver that cannot be made (a class that extends one only some devices
 * have, as a push service's) ended an app at launch that a device runs, and every constructor and static initializer
 * was part of the launch.
 *
 * <p>scripts/relocate-libs.java puts {@link #lazy} where Robolectric's {@code AndroidTestEnvironment} makes a receiver,
 * and {@link #className} where its {@code ShadowInstrumentation} compares an explicit broadcast's component with a
 * receiver's class.
 */
public final class ManifestReceivers {
  private ManifestReceivers() {}

  /** What is registered for the manifest's receiver [name] until a broadcast reaches it. */
  public static BroadcastReceiver lazy(String name, LoadedApk apk) {
    return new Lazy(name, apk);
  }

  /** The class of the app's receiver that [receiver] stands for, or its own. */
  public static String className(Object receiver) {
    return receiver instanceof Lazy lazy ? lazy.name : receiver.getClass().getName();
  }

  private static final class Lazy extends BroadcastReceiver {
    final String name;
    private final LoadedApk apk;

    Lazy(String name, LoadedApk apk) {
      this.name = name;
      this.apk = apk;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
      if (!forManifests(context, intent)) return;
      BroadcastReceiver receiver = make(intent);
      receiver.setPendingResult(getPendingResult());
      // abortBroadcast() is the shadow's, which stops the receivers after this one through a flag they share.
      AtomicBoolean abort = ReflectionHelpers.getField(Shadow.<ShadowBroadcastReceiver>extract(this), "abort");
      ReflectionHelpers.setField(ShadowBroadcastReceiver.class, Shadow.extract(receiver), "abort",
          abort != null ? abort : new AtomicBoolean());
      receiver.onReceive(context, intent);
      // The receiver took the result with goAsync() and finishes it: whoever delivers to this one must not.
      if (receiver.getPendingResult() == null) goAsync();
    }

    /**
     * Whether a device would give a manifest's receiver this broadcast. Robolectric gives it every one its filter
     * matches: the battery's, the radios' and each minute's are for registered receivers only, and CONNECTIVITY_ACTION
     * is too for an app that targets Android 7 or later (PackageManager drops it from the filter).
     */
    private static boolean forManifests(Context context, Intent intent) {
      if ((intent.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) != 0) return false;
      return !ConnectivityManager.CONNECTIVITY_ACTION.equals(intent.getAction()) || intent.getComponent() != null
          || context.getApplicationInfo().targetSdkVersion < Build.VERSION_CODES.N;
    }

    private BroadcastReceiver make(Intent intent) {
      AppComponentFactory factory = apk.getAppFactory();
      if (factory == null) factory = AppComponentFactory.DEFAULT;
      try {
        return factory.instantiateReceiver(Shadow.class.getClassLoader(), name, intent);
      } catch (Exception e) {
        throw new RuntimeException("Unable to instantiate receiver " + name + ": " + e, e);
      }
    }

    @Override
    public String toString() {
      return "manifest receiver " + name;
    }

    // Robolectric's instrumented BroadcastReceiver has this, which javac does not see (as AdbShell's).
    public Object $$robo$getData() {
      try {
        return BroadcastReceiver.class.getField("__robo_data__").get(this);
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
