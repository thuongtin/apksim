package dev.apksim;

import android.app.Application;
import android.content.pm.PackageManager;
import android.os.Build;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowBuild;

/**
 * Build.getSerial() with the check the phone service makes (TelephonyPermissions.checkCallingOrSelfReadDeviceIdentifiers,
 * Android 10 and later): the serial for an app that holds the privileged permission, "unknown" for one that targets less
 * than 29 and holds READ_PHONE_STATE, a SecurityException for every other. Robolectric gives any app the serial. Not here:
 * the other ways in, a device or profile owner, a carrier's app and the READ_DEVICE_IDENTIFIERS app op.
 */
@Implements(Build.class)
public class ShadowSimBuild extends ShadowBuild {
  @Implementation(minSdk = 26)
  protected static String getSerial() {
    if (holds("android.permission.READ_PRIVILEGED_PHONE_STATE")) return DeviceIdentity.serial();
    int target = CompatTable.targetSdk();
    if (target > 0 && target < Build.VERSION_CODES.Q && holds("android.permission.READ_PHONE_STATE")) return Build.UNKNOWN;
    throw new SecurityException("getSerial: The uid " + android.os.Process.myUid()
        + " does not meet the requirements to access device identifiers.");
  }

  /**
   * False before there is an Application to ask: in a static initializer, or the Application's own constructor. The field
   * and not getApplication(), which makes the Application when there is none and so called that constructor for ever.
   */
  private static boolean holds(String permission) {
    Application app = RuntimeEnvironment.application;
    return app != null && app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
  }
}
