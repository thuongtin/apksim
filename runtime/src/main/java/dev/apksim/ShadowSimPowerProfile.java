package dev.apksim;

import com.android.internal.os.PowerProfile;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * The battery's capacity in the device's power_profile.xml, which apps read through reflection for want of an API: a
 * named device's, else the same default BatteryManager's charge is counted from (DeviceProfile.batteryMah), and not the
 * framework's own file's, a template that says 2 mAh. The other figures (mA per component) are always the template's.
 */
@Implements(value = PowerProfile.class, isInAndroidSdk = false)
public class ShadowSimPowerProfile {
  @org.robolectric.annotation.RealObject private PowerProfile real;

  @Implementation
  protected double getBatteryCapacity() {
    return getAveragePower(PowerProfile.POWER_BATTERY_CAPACITY);
  }

  @Implementation
  protected double getAveragePower(String type) {
    if (PowerProfile.POWER_BATTERY_CAPACITY.equals(type)) return DeviceProfile.batteryMah();
    return org.robolectric.shadow.api.Shadow.directlyOn(real, PowerProfile.class, "getAveragePower", ClassParameter.from(String.class, type));
  }
}
