package dev.apksim;

import android.Manifest;
import android.app.Application;
import android.content.pm.PackageManager;
import android.os.Process;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowCarrierConfigManager;
import org.robolectric.shadows.ShadowSubscriptionManager;
import org.robolectric.shadows.ShadowTelecomManager;
import org.robolectric.shadows.ShadowTelephonyManager;

/**
 * Permission checks a device makes and Robolectric's shadows skip or leave granted (issue 955). Telephony,
 * telecom, subscription and carrier-config shadows read static flags that default to granted: those flags follow
 * the app's real grant once a telephony shadow has loaded, and at each grant or revoke of a telephony permission.
 * Other managers check here.
 */
public final class PermissionGuards {
  private PermissionGuards() {}

  /** Adapter getters the control channel and dumpsys read, which must not need the app's Bluetooth permission. */
  private static final ThreadLocal<Boolean> SKIP_BLUETOOTH = ThreadLocal.withInitial(() -> false);

  /**
   * True once a telephony shadow class has initialized. Until then {@link #syncTelephony()} does not load those
   * classes: an app that never touches telephony keeps them unloaded.
   */
  private static volatile boolean telephonyShadowsReady;

  public static boolean granted(String permission) {
    android.content.Context context = context();
    if (context == null) return false;
    return context.checkPermission(permission, Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED;
  }

  static boolean privilegedPhoneState() {
    return granted("android.permission.READ_PRIVILEGED_PHONE_STATE");
  }

  // TelephonyPermissions.reportAccessDeniedToReadIdentifiers (API 37). False is the
  // pre-Q compatibility result: null for telephony and Build.UNKNOWN for the serial.
  static boolean readIdentifier(String getter) {
    if (privilegedPhoneState()) return true;
    // The APK's own target, not CompatTable's, which is -1 with -Dapksim.compatTable=false. ApplicationInfo is there
    // before any app code (AppBinding.bound); with none, targetSdk() answers 37 and the read is denied.
    if (targetSdk() < android.os.Build.VERSION_CODES.Q && granted(Manifest.permission.READ_PHONE_STATE)) {
      return false;
    }
    throw new SecurityException(getter + ": The uid " + Process.myUid()
        + " does not meet the requirements to access device identifiers.");
  }

  /** Whether [pkg] holds it, one of a desktop's apps. Without a desktop there is only the one app. */
  public static boolean granted(String permission, String pkg) {
    return DesktopIpc.hasPackage(pkg) ? DesktopIpc.holdsPermission(pkg, permission) : granted(permission);
  }

  static boolean grantedAny(String... permissions) {
    for (String p : permissions) if (granted(p)) return true;
    return false;
  }

  /** Throws {@link SecurityException} naming [permission] when the app does not hold it. */
  static void need(String permission) {
    if (granted(permission)) return;
    String name = packageName();
    String pkg = name != null ? name : "?";
    throw new SecurityException("Permission Denial: " + pkg + " (pid=" + Process.myPid() + ", uid=" + Process.myUid()
        + ") requires " + permission);
  }

  static void needAny(String... permissions) {
    if (grantedAny(permissions)) return;
    need(permissions[0]);
  }

  public static boolean skipBluetooth() {
    return Boolean.TRUE.equals(SKIP_BLUETOOTH.get());
  }

  static <T> T withoutBluetoothCheck(java.util.function.Supplier<T> body) {
    boolean was = skipBluetooth();
    SKIP_BLUETOOTH.set(true);
    try {
      return body.get();
    } finally {
      SKIP_BLUETOOTH.set(was);
    }
  }

  static void withoutBluetoothCheck(Runnable body) {
    withoutBluetoothCheck(() -> {
      body.run();
      return null;
    });
  }

  /** Called from a telephony shadow's static initializer, the first time that manager is loaded. */
  static void telephonyShadowsReady() {
    if (telephonyShadowsReady) return;
    synchronized (PermissionGuards.class) {
      if (telephonyShadowsReady) return;
      telephonyShadowsReady = true;
      applyTelephonyFlags();
    }
  }

  /**
   * Robolectric's telephony flags follow the grant. No-op until a telephony shadow has loaded, so install does not
   * initialize those classes. The setters write static fields and do not look up the system services.
   */
  public static void syncTelephony() {
    if (!telephonyShadowsReady) return;
    applyTelephonyFlags();
  }

  /** {@link #syncTelephony} only when [permissions] includes one those flags follow. */
  public static void syncTelephony(String... permissions) {
    if (permissions == null) {
      syncTelephony();
      return;
    }
    for (String p : permissions) {
      if (telephonyPermission(p)) {
        syncTelephony();
        return;
      }
    }
  }

  static boolean telephonyPermission(String permission) {
    return Manifest.permission.READ_PHONE_STATE.equals(permission)
        || Manifest.permission.READ_PHONE_NUMBERS.equals(permission)
        || Manifest.permission.CALL_PHONE.equals(permission)
        || Manifest.permission.MANAGE_OWN_CALLS.equals(permission);
  }

  private static void applyTelephonyFlags() {
    boolean phoneState = granted(Manifest.permission.READ_PHONE_STATE);
    boolean phoneNumbers = granted(Manifest.permission.READ_PHONE_NUMBERS);
    // ShadowTelecomManager.placeCall is the only consumer of callPhonePermission, and ShadowSimTelecomManager
    // enforces CALL_PHONE vs self-managed MANAGE_OWN_CALLS before calling super.placeCall.
    boolean callPhone = granted(Manifest.permission.CALL_PHONE) || granted(Manifest.permission.MANAGE_OWN_CALLS);
    new ShadowTelephonyManager().setReadPhoneStatePermission(phoneState);
    ShadowTelecomManager telecom = new ShadowTelecomManager();
    telecom.setReadPhoneStatePermission(phoneState);
    telecom.setCallPhonePermission(callPhone);
    ShadowSubscriptionManager subscriptions = new ShadowSubscriptionManager();
    subscriptions.setReadPhoneStatePermission(phoneState);
    subscriptions.setReadPhoneNumbersPermission(phoneNumbers);
    new ShadowCarrierConfigManager().setReadPhoneStatePermission(phoneState);
  }

  public static int targetSdk() {
    android.content.pm.ApplicationInfo info = info();
    return info != null ? info.targetSdkVersion : 37;
  }

  public static String packageName() {
    android.content.pm.ApplicationInfo info = info();
    return info != null ? info.packageName : null;
  }

  /**
   * {@link android.telephony.TelephonyManager#getLine1Number}: READ_PHONE_NUMBERS, READ_SMS, or READ_PHONE_STATE
   * below target 30. Robolectric's shadow only looks at the READ_PHONE_STATE flag.
   */
  static boolean line1NumberAllowed() {
    if (granted(Manifest.permission.READ_PHONE_NUMBERS) || granted(Manifest.permission.READ_SMS)) return true;
    return targetSdk() < 30 && granted(Manifest.permission.READ_PHONE_STATE);
  }

  static void needLine1Number() {
    if (!line1NumberAllowed()) need(Manifest.permission.READ_PHONE_NUMBERS);
  }

  /**
   * {@link android.telephony.TelephonyManager#getDataNetworkType}, {@code getVoiceNetworkType}, and (from target 30)
   * {@code getNetworkType}: READ_PHONE_STATE or the normal READ_BASIC_PHONE_STATE.
   */
  static void needBasicPhoneState() {
    if (granted(Manifest.permission.READ_PHONE_STATE) || granted(Manifest.permission.READ_BASIC_PHONE_STATE)) return;
    need(Manifest.permission.READ_PHONE_STATE);
  }

  /** {@link android.telephony.TelephonyManager#getCallState} and {@code getCallStateForSubscription}: no permission below target 31. */
  static void needCallState() {
    if (targetSdk() < 31) return;
    need(Manifest.permission.READ_PHONE_STATE);
  }

  /**
   * {@link android.telecom.TelecomManager#getPhoneAccount}: READ_PHONE_NUMBERS from target 31; no permission below
   * target 31 (Android's ENABLE_GET_PHONE_ACCOUNT_PERMISSION_PROTECTION starts at 31).
   */
  static void needPhoneAccount() {
    if (targetSdk() < 31) return;
    need(Manifest.permission.READ_PHONE_NUMBERS);
  }

  /**
   * Who asks about permissions: the app, or the system context before it is made and attached. The grants (the install's,
   * InstallState.beforeApplication) are there already then, and kept by process and user, so it answers the same.
   */
  public static android.content.Context context() {
    Application app = app();
    return app != null ? app : RuntimeEnvironment.systemContext;
  }

  /**
   * The app, or null before it is made and until its {@code super.attachBaseContext}: a ContextWrapper with nothing in
   * it, which throws at every question. Not getApplication(), which makes it, and is asked here while it is being made.
   */
  private static Application app() {
    Application app = RuntimeEnvironment.application;
    return app != null && app.getBaseContext() != null ? app : null;
  }

  /** The app's ApplicationInfo, which the process has before the app itself (AppBinding.bound); null before that. */
  private static android.content.pm.ApplicationInfo info() {
    Application app = app();
    if (app != null) return app.getApplicationInfo();
    String pkg = android.app.ActivityThread.currentPackageName();
    try {
      return pkg == null ? null : RuntimeEnvironment.systemContext.getPackageManager().getApplicationInfo(pkg, 0);
    } catch (PackageManager.NameNotFoundException e) {
      return null;
    }
  }
}
