package dev.apksim;

import android.app.Application;
import android.os.Build;
import dalvik.system.VMRuntime;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.robolectric.shadows.ShadowSystemProperties;
import org.robolectric.shadows.ShadowVMRuntime;
import org.robolectric.util.ReflectionHelpers;

/**
 * Who the device says it is. Before the Application is made ({@link #beforeApplication}, from SimRunner), so its static
 * initializers and attachBaseContext read it too: the ABI, the device's identity ({@link DeviceFigures}) and
 * --build, on every surface alike: Build, SystemProperties, native properties (ElfLoader) and {@code getprop}
 * (AdbShell), all from {@link #properties}. Then, just before Application.onCreate, in running instances and test runs
 * alike (ShadowSimInstrumentation.callApplicationOnCreate):
 * <ul>
 *   <li>its serial number ({@code --serial VALUE}, -Dapksim.serial; by default 16 letters and digits derived from the data
 *       slot: the same each launch of one slot (one device), another for another slot (instance-1, serve-0), and the default
 *       slot's in test runs). adb's shell has it as ro.serialno. An app gets what a device gives one ({@link ShadowSimBuild}):
 *       a SecurityException from Build.getSerial() without the privileged permission, and "unknown" in Build.SERIAL unless it
 *       targets less than 28. For such an app the field is set here and not before attachBaseContext, because the slot is not
 *       taken earlier.</li>
 *   <li>system features (SystemFeatures: a device's defaults for its kind, then {@code --feature NAME}, repeatable,
 *       -Dapksim.features=a,b; {@code NAME=false} takes one away): Robolectric's package manager has only a few, so
 *       an app that tells device variants apart by FEATURE_CAMERA_ANY always saw the camera-less one. Then the
 *       Bluetooth adapter, which follows android.hardware.bluetooth (Bluetooth).</li>
 * </ul>
 * {@code --build FIELD=VALUE} (repeatable, -Dapksim.build.FIELD=VALUE) is any Build or Build.VERSION field: MODEL,
 * MANUFACTURER, BRAND, DEVICE, PRODUCT, VERSION.RELEASE, VERSION.SECURITY_PATCH..., typed by the field (String, int,
 * long, boolean, String[] from a comma list). It wins over the device's, and the properties the field is read
 * from ({@link #FIELDS}) change with it. A {@code --prop} of the property Android reads a field from sets the field
 * too, unless --build names it ({@link SysProps}).
 *
 * Robolectric's ShadowBuild and package manager reset all of it between tests (Build's static initializer runs again),
 * and both run again for the next test.
 */
final class DeviceIdentity {
  private DeviceIdentity() {}

  /** Build.TIME, Android 17's (the API 37 emulator's image, 2026-10-12). Robolectric leaves it at the one of a device without the property, -1 s. */
  private static final long BUILD_TIME = 1_791_779_392_000L;

  /** Build's fields with the property Android reads each from (Build.java, Build.VERSION); TIME is in {@link #apply}. */
  private static final String[][] FIELDS = {
      {"BRAND", "ro.product.brand"}, {"MANUFACTURER", "ro.product.manufacturer"}, {"MODEL", "ro.product.model"},
      {"PRODUCT", "ro.product.name"}, {"DEVICE", "ro.product.device"}, {"BOARD", "ro.product.board"},
      {"HARDWARE", "ro.hardware"}, {"SOC_MANUFACTURER", "ro.soc.manufacturer"}, {"SOC_MODEL", "ro.soc.model"},
      {"ID", "ro.build.id"}, {"DISPLAY", "ro.build.display.id"}, {"TYPE", "ro.build.type"}, {"TAGS", "ro.build.tags"},
      {"USER", "ro.build.user"}, {"HOST", "ro.build.host"}, {"FINGERPRINT", "ro.build.fingerprint"},
      {"BOOTLOADER", "ro.bootloader"}, {"VERSION.INCREMENTAL", "ro.build.version.incremental"},
      {"VERSION.SECURITY_PATCH", "ro.build.version.security_patch"}, {"VERSION.RELEASE", "ro.build.version.release"},
      {"VERSION.RELEASE_OR_CODENAME", "ro.build.version.release_or_codename"},
      {"VERSION.RELEASE_OR_PREVIEW_DISPLAY", "ro.build.version.release_or_preview_display"},
  };

  /** What a fingerprint is made of: brand/name/device:release/id/incremental:type/tags. */
  private static final String[] FINGERPRINT_PARTS = {"ro.product.brand", "ro.product.name", "ro.product.device",
      "ro.build.version.release", "ro.build.id", "ro.build.version.incremental", "ro.build.type", "ro.build.tags"};

  /** Before the Application is made (SimRunner, at each launch and each test's setup), after DeviceFigures.launching. */
  static void beforeApplication() {
    cpu();
    ReflectionHelpers.setStaticField(Build.class, "TIME", BUILD_TIME);
    Map<String, String> properties = properties();
    apply(properties);
    retailBuild(properties);
    buildFields();
    SysProps.buildToNative();  // native code's Build properties, as the fields are now (--build's too)
    typeFlags();
  }

  /** Build.IS_USER and its siblings, from whatever TYPE ended up as: a device's, a retail build's or --build's. */
  private static void typeFlags() {
    Map<String, String> given = buildOptions();
    for (String[] f : new String[][] {{"IS_USER", "user"}, {"IS_USERDEBUG", "userdebug"}, {"IS_ENG", "eng"}}) {
      if (!given.containsKey(f[0])) ReflectionHelpers.setStaticField(Build.class, f[0], f[1].equals(Build.TYPE));
    }
  }

  /**
   * In a test run, which has no profile, and with nothing from --build, Build.TYPE and TAGS read Robolectric's "unknown"
   * and "robolectric", which no device's do: they are a retail build's, in Build and in the properties it is read from.
   * Its names and fingerprint stay Robolectric's. adb shell's getprop has its own values ({@code AdbShell.props}).
   */
  private static void retailBuild(Map<String, String> properties) {
    if (DeviceFigures.current() != null) return;
    for (String[] f : new String[][] {{"TYPE", "ro.build.type", "user"}, {"TAGS", "ro.build.tags", "release-keys"}}) {
      if (properties.containsKey(f[1])) continue;  // --build's
      ShadowSystemProperties.override(f[1], f[2]);
      ReflectionHelpers.setStaticField(Build.class, f[0], f[2]);
    }
  }

  /** Over {@code p}, what an app's Build reads, under the property each field is read from: getprop and Build agree. */
  static void asBuild(Map<String, String> p) {
    for (String[] f : FIELDS) {
      boolean version = f[0].startsWith("VERSION.");
      String v = ReflectionHelpers.getStaticField(version ? Build.VERSION.class : Build.class,
          version ? f[0].substring("VERSION.".length()) : f[0]);
      if (v == null || v.equals(Build.UNKNOWN)) p.remove(f[1]);
      else p.put(f[1], v);
    }
  }

  /**
   * The identity's system properties: the device's, and over them what --build says, by the property its field is
   * read from. "" is one the device has and nobody published: absent on every surface, "unknown" in Build. A test
   * run without --build keeps Robolectric's.
   */
  static Map<String, String> properties() {
    DeviceFigures profile = DeviceFigures.current();
    Map<String, String> out = new TreeMap<>();
    if (profile != null) {
      out.putAll(profile.properties());
      Device d = Device.peek();
      String release = buildOptions().getOrDefault("VERSION.RELEASE", Build.VERSION.RELEASE);
      // On a release build these two are the release; Robolectric's build.prop has neither, so they read "unknown".
      for (String k : new String[] {"release", "release_or_codename", "release_or_preview_display"}) out.put("ro.build.version." + k, release);
      out.put("ro.build.characteristics", d.characteristics());
    }
    if (!TestActivities.testRun() || profile != null) {
      out.put("ro.sf.lcd_density", String.valueOf(Math.round(Device.peek().density() * 160)));
    }
    Map<String, String> given = buildOptions();
    if (given.isEmpty()) {
      applyPhoneTo(out);
      return out;
    }
    String print = out.getOrDefault("ro.build.fingerprint", "");
    // The release went into the map above: it is compared with the one in the fingerprint itself.
    boolean fingerprintStands = print.contains(":" + given.getOrDefault("VERSION.RELEASE", Build.VERSION.RELEASE) + "/");
    for (String[] f : FIELDS) {
      String v = given.get(f[0]);
      if (v == null) continue;
      String was = out.put(f[1], v);
      if (!v.equals(was) && java.util.Arrays.asList(FINGERPRINT_PARTS).contains(f[1])) fingerprintStands = false;
    }
    // The device's fingerprint names the build it is of: with another brand or build ID given it is nobody's.
    if (profile != null && !fingerprintStands && given.get("FINGERPRINT") == null) out.put("ro.build.fingerprint", "");
    String time = given.get("TIME");
    if (time != null && time.matches("\\d{4,18}")) out.put("ro.build.date.utc", time.substring(0, time.length() - 3));
    applyPhoneTo(out);
    return out;
  }

  /** The simulated phone's gsm.* and persist.* properties, on every launch (with or without a device profile). */
  private static void applyPhoneTo(Map<String, String> out) {
    out.putAll(PhoneProfile.current().properties());
  }

  /** Re-applies only the phone's properties after the data slot is taken (serve and ordinary launches). */
  static void applyPhoneProperties() {
    PhoneProfile p = PhoneProfile.current();
    for (String key : new String[] {"gsm.current.phone-type", "persist.radio.multisim.config", "gsm.sim.state",
        "gsm.operator.isroaming", "gsm.sim.operator.numeric", "gsm.sim.operator.alpha", "gsm.sim.operator.iso-country",
        "gsm.operator.numeric", "gsm.operator.alpha", "gsm.operator.iso-country", "gsm.network.type"}) {
      String value = p.properties().get(key);
      ShadowSystemProperties.override(key, value == null || value.isEmpty() ? null : value);
    }
  }

  /**
   * One of those that name the product, or null or "" when nothing says it: for adb's banner, which a client may ask for
   * before the framework is up, so without Build.
   */
  static String product(String property) {
    for (String[] f : FIELDS) {
      if (!f[1].equals(property)) continue;
      String given = buildOptions().get(f[0]);
      if (given != null) return given;
    }
    DeviceFigures profile = DeviceFigures.current();
    return profile == null ? DeviceTable.own(Device.peek().kind()).get(property) : profile.get(property);
  }

  private static void apply(Map<String, String> properties) {
    // null takes Robolectric's own ("robolectric") away: SystemProperties.get then gives the caller's default.
    properties.forEach((k, v) -> ShadowSystemProperties.override(k, v.isEmpty() ? null : v));
    if (DeviceFigures.current() == null) return;  // --build alone sets its fields itself
    for (String[] f : FIELDS) {
      String v = properties.get(f[1]);
      if (v == null) continue;
      boolean version = f[0].startsWith("VERSION.");
      ReflectionHelpers.setStaticField(version ? Build.VERSION.class : Build.class,
          version ? f[0].substring("VERSION.".length()) : f[0], v.isEmpty() ? Build.UNKNOWN : v);
    }
    String date = properties.get("ro.build.date.utc");
    if (date != null && !date.isEmpty()) ReflectionHelpers.setStaticField(Build.class, "TIME", Long.parseLong(date) * 1000);
  }

  /**
   * The CPU the device says it has, before the Application is made: native library loaders and SDKs read it in a static initializer or attachBaseContext, before the rest of the
   * identity is set. Robolectric's build.prop names 32-bit ARM ABIs only, in the 64-bit list too, so an app that looks
   * for its own ABI there found a device it does not run on. The answer is the ABI whose libraries apksim loads
   * (HostOs.apkAbi) and no 32-bit one, as on a 64-bit-only device: the system properties, which Build's static
   * initializer reads again at each reset, Build's fields, and the runtime's instruction set.
   */
  private static void cpu() {
    String abi = HostOs.apkAbi();
    ShadowSystemProperties.override("ro.product.cpu.abi", abi);
    ShadowSystemProperties.override("ro.product.cpu.abi2", "");
    ShadowSystemProperties.override("ro.product.cpu.abilist", abi);
    ShadowSystemProperties.override("ro.product.cpu.abilist32", "");
    ShadowSystemProperties.override("ro.product.cpu.abilist64", abi);
    ReflectionHelpers.setStaticField(Build.class, "SUPPORTED_ABIS", new String[] {abi});
    ReflectionHelpers.setStaticField(Build.class, "SUPPORTED_32_BIT_ABIS", new String[0]);
    ReflectionHelpers.setStaticField(Build.class, "SUPPORTED_64_BIT_ABIS", new String[] {abi});
    ReflectionHelpers.setStaticField(Build.class, "CPU_ABI", abi);
    ReflectionHelpers.setStaticField(Build.class, "CPU_ABI2", "");
    ShadowVMRuntime.setCurrentInstructionSet(VMRuntime.getInstructionSet(abi));  // null after each reset
  }

  /** Build.SERIAL, which an app that targets 28 or more reads as "unknown" (idempotent, safe before attachBaseContext). */
  static void seedBuildSerial() {
    boolean before28 = CompatTable.targetSdk() > 0 && CompatTable.targetSdk() < Build.VERSION_CODES.P;
    ReflectionHelpers.setStaticField(Build.class, "SERIAL", before28 ? serial() : Build.UNKNOWN);
  }

  static void beforeApplicationOnCreate(Application app) {
    try {
      seedBuildSerial();
      try {
        Sensors.beforeApplicationOnCreate(app);  // before SystemFeatures, which lists its features; a failure here skips only the sensors
      } catch (RuntimeException e) {
        System.err.println("[apksim] sensors: " + e);
      }
      SystemFeatures.beforeApplicationOnCreate(app);
      Bluetooth.beforeApplicationOnCreate(app);
      Cameras.install(app);
      if (Device.peek().glasses() || Boolean.getBoolean("apksim.glasses")) Glasses.beforeApplicationOnCreate(app);
      Microphone.install();
    } catch (RuntimeException e) {
      System.err.println("[apksim] device identity: " + e);
    }
    // Health Connect's service and its records (the slot's in a running instance, the seeds alone in a test): a step
    // of its own, so a failure above never leaves the last test's records in place. A --health that does not load is
    // a bad launch option: exit 2 for a running instance; in a test run each test's setup fails.
    // When --health is absent and Health has never been used in this process, defer loading all 46 android.health.connect
    // classes until ServiceManager.getService("healthconnect") or the `health` command runs.
    java.nio.file.Path healthDir = TestActivities.testRun() ? null : SlotDevice.currentDir();
    LazyBinderServices.setHealthContext(app, healthDir, Storage::tmpTag);
    if (System.getProperty("apksim.health.0") != null || LazyBinderServices.healthInitialized()) {
      try {
        dev.apksim.health.Health.reset(app, healthDir, Storage::tmpTag);
      } catch (IllegalArgumentException e) {
        System.err.println("[apksim] " + e.getMessage());
        if (!TestActivities.testRun() && System.getProperty("apksim.package") != null) {
          Exits.log(2, "bad --health");
          Standby.halt(2);
        }
        throw e;
      } catch (RuntimeException e) {
        System.err.println("[apksim] health connect: " + e);
      }
    }
  }

  /** The serial: --serial, else --prop ro.serialno, else one derived from the data slot this instance holds. */
  static String serial() {
    String s = System.getProperty("apksim.serial");
    if (s != null && !s.isEmpty()) return s;
    s = SysProps.get("ro.serialno");  // --prop: where Android's comes from
    if (s != null) return s;
    // Storage, not Host: a standby's warm-up comes here too, and Host's statics must wait for the launch's properties.
    return defaultSerial(TestActivities.testRun() ? null : Storage.heldSlot());
  }

  /** {@link #serial}, or null while it depends on a data slot this instance has not taken yet (adb answers before that). */
  static String serialIfKnown() {
    return System.getProperty("apksim.serial", "").isEmpty() && !TestActivities.testRun() && Storage.heldSlot() == null ? null : serial();
  }

  /**
   * 16 upper-case letters and digits from SHA-256 of the slot's name ("default" when there is none), a letter
   * first and a digit second so the string has both, as most devices' serials do.
   */
  static String defaultSerial(String slot) {
    String of = System.getProperty("apksim.identitySeed");  // --identity-seed
    if (of != null && !of.isEmpty()) slot = of;
    byte[] h;
    try {
      h = MessageDigest.getInstance("SHA-256").digest(("apksim-serial:" + (slot == null ? "default" : slot))
          .getBytes(StandardCharsets.UTF_8));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    String digits = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    char[] out = new char[16];
    for (int i = 0; i < out.length; i++) out[i] = digits.charAt((h[i] & 0xff) % 36);
    out[0] = (char) ('A' + (h[16] & 0xff) % 26);
    out[1] = (char) ('0' + (h[17] & 0xff) % 10);
    return new String(out);
  }

  /**
   * The name Settings and Bluetooth start with: a MODEL that --build or --prop gave, else the name the device is sold
   * under (Samsung's do), else its model.
   */
  static String deviceName() {
    String given = buildOptions().get("MODEL");
    if (given != null) return given;
    String sold = DeviceFigures.marketingName();
    return sold != null ? sold : Build.MODEL;
  }

  /** The Build fields to set, by name (upper case): those of a --prop (SysProps), then -Dapksim.build.FIELD=VALUE, which wins. */
  static Map<String, String> buildOptions() {
    Map<String, String> out = new TreeMap<>();
    SysProps.buildFields(out);
    for (String k : System.getProperties().stringPropertyNames()) {
      if (k.startsWith("apksim.build.")) out.put(k.substring("apksim.build.".length()).toUpperCase(Locale.ROOT), System.getProperty(k));
    }
    return out;
  }

  private static void buildFields() {
    for (Map.Entry<String, String> e : buildOptions().entrySet()) {
      try {
        setBuildField(e.getKey(), e.getValue());
      } catch (RuntimeException | ReflectiveOperationException x) {
        System.err.println("[apksim] --build " + e.getKey() + "=" + e.getValue() + ": " + x.getMessage());
      }
    }
  }

  /** The parts of a comma list, as a String[] field takes them. */
  static List<String> list(String value) {
    List<String> parts = new ArrayList<>();
    for (String p : value.split(",")) if (!p.isBlank()) parts.add(p.trim());
    return parts;
  }

  /** Sets Build.NAME, or Build.VERSION.NAME for "VERSION.NAME", from [value] in the field's type. */
  static void setBuildField(String name, String value) throws ReflectiveOperationException {
    Class<?> owner = Build.class;
    String field = name;
    if (name.startsWith("VERSION.")) {
      owner = Build.VERSION.class;
      field = name.substring("VERSION.".length());
    }
    if (owner == Build.VERSION.class && (field.equals("SDK_INT") || field.equals("SDK"))) {
      throw new IllegalArgumentException("the API level is the framework's (37): it cannot be changed");
    }
    if (owner == Build.class && field.equals("SERIAL")) {
      throw new IllegalArgumentException("use --serial");
    }
    Field f = owner.getDeclaredField(field);
    if (!Modifier.isStatic(f.getModifiers()) || !Modifier.isPublic(f.getModifiers())) {
      throw new NoSuchFieldException(name + " is not a public static field of " + owner.getName());
    }
    Class<?> t = f.getType();
    Object v;
    if (t == String.class) v = value;
    else if (t == int.class) v = Integer.parseInt(value);
    else if (t == long.class) v = Long.parseLong(value);
    else if (t == boolean.class) v = Boolean.parseBoolean(value);
    else if (t == String[].class) v = list(value).toArray(new String[0]);
    else throw new IllegalArgumentException("field type " + t.getName() + " is not supported");
    ReflectionHelpers.setStaticField(owner, field, v);
  }
}
