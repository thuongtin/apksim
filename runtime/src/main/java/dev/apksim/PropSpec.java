package dev.apksim;

import java.nio.charset.StandardCharsets;

/**
 * An Android system property as {@code --prop NAME=VALUE} and {@code adb shell setprop} take it, checked as Android's
 * init does (IsLegalPropertyName and IsLegalPropertyValue, system/core/init/util.cpp). No Android types: {@code apksim
 * serve} checks an app's launch options with it, in a JVM without the framework. {@link SysProps} keeps the values.
 */
public record PropSpec(String name, String value) {
  /** PROP_VALUE_MAX without its NUL: the longest value, in UTF-8 bytes. A {@code ro.} property's may be longer. */
  static final int VALUE_MAX = 91;

  /** Parses {@code NAME=VALUE}, the value being everything after the first {@code =}; throws with the reason. */
  public static PropSpec parse(String s) {
    int eq = s.indexOf('=');
    if (eq < 1) throw new IllegalArgumentException("--prop takes NAME=VALUE");
    PropSpec p = new PropSpec(s.substring(0, eq), s.substring(eq + 1));
    check(p.name, p.value);
    if (ofPhone(p.name)) {
      throw new IllegalArgumentException(p.name + " is the simulated phone's: --phone and --no-sim set it");
    }
    return p;
  }

  /**
   * The simulated phone's keys (PhoneProfile), for {@code --prop} and {@code setprop} alike. A device's shell cannot set
   * them, and here a value would leave TelephonyManager saying something else.
   */
  static boolean ofPhone(String name) {
    return name.startsWith("gsm.") || name.startsWith("persist.radio.");
  }

  /** Throws {@link IllegalArgumentException} with the reason when Android would refuse the name or the value. */
  static void check(String name, String value) {
    if (!name.matches("[A-Za-z0-9_.@:-]+") || name.startsWith(".") || name.endsWith(".") || name.contains("..")) {
      throw new IllegalArgumentException("'" + name + "' is not a property name: letters, digits, _ - @ : and single dots inside");
    }
    if (!name.startsWith("ro.") && value.getBytes(StandardCharsets.UTF_8).length > VALUE_MAX) {
      throw new IllegalArgumentException("the value of " + name + " is longer than " + VALUE_MAX + " bytes (only a ro. property's may be)");
    }
    if (name.startsWith("ro.build.version.sdk")) {  // and sdk_full: what Build.VERSION.SDK_INT is
      throw new IllegalArgumentException(name + " cannot be changed: the API level is the framework's");
    }
  }
}
