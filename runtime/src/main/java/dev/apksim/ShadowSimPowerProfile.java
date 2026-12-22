package dev.apksim;

import com.android.internal.os.PowerProfile;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * The battery's capacity in the device's power_profile.xml, which apps read through reflection for want of an API: a
 * named device's published one (DeviceProfile), else the one BatteryManager's counter tells of. The framework's own file
 * is a template that says 1000 mAh. The other figures (mA per component) stay the template's.
 */
@Implements(value = PowerProfile.class, isInAndroidSdk = false)
public class ShadowSimPowerProfile {
  @org.robolectric.annotation.RealObject private PowerProfile real;

  @Implementation
  protected double getBatteryCapacity() {
    return DeviceProfile.batteryMah(ShadowSimBatteryManager.FULL_MAH);
  }

  @Implementation
  protected double getAveragePower(String type) {
    if (PowerProfile.POWER_BATTERY_CAPACITY.equals(type)) return getBatteryCapacity();
    return org.robolectric.shadow.api.Shadow.directlyOn(real, PowerProfile.class, "getAveragePower", ClassParameter.from(String.class, type));
  }
}
