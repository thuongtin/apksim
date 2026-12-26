package dev.apksim;

import android.os.Build;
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
    return PermissionGuards.readIdentifier("getSerial") ? DeviceIdentity.serial() : Build.UNKNOWN;
  }
}
