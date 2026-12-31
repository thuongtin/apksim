package dev.apksim.health;

import android.app.ActivityThread;
import android.app.ApplicationPackageManager;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningDetails;
import android.content.pm.SigningInfo;
import android.os.Process;
import dev.apksim.serve.ApkSigners;
import java.nio.file.Path;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowApplicationPackageManager;

/**
 * The app's own PackageInfo says which of its permissions are granted (REQUESTED_PERMISSION_GRANTED), as the
 * granted set the app's checkSelfPermission reads. Robolectric keeps the two apart: grants (ShadowApplication's, which
 * the permission prompt, {@code permission grant}, {@code pm grant} and {@code --permissions grant} change) never
 * reached the PackageInfo flags, and AndroidX's HealthConnectClient reads exactly those for
 * {@code getGrantedPermissions()} on API 34+, so an app that had been granted everything still saw nothing granted.
 * {@code PackageManager.checkPermission} of the app's own package answers from that set too (Robolectric: granted,
 * whatever the manifest asks for). It also stamps the app's install
 * times ({@link #stampInstallTime}) and names every installed package's signer when it is asked for
 * ({@code GET_SIGNATURES}, {@code GET_SIGNING_CERTIFICATES}, {@code hasSigningCertificate}; {@link #signers}).
 * The manifest's {@code <property>} elements are {@link dev.apksim.ManifestProperties}'s.
 */
@Implements(value = ApplicationPackageManager.class, isInAndroidSdk = false)
public class ShadowSimPackageManager extends ShadowApplicationPackageManager {
  private record CachedSigners(SigningDetails details) {}
  /** By the path of an installed APK, which does not change while the app runs. */
  private static final java.util.Map<String, CachedSigners> cachedSigners = new java.util.concurrent.ConcurrentHashMap<>();

  /**
   * The certificate of a package that is not there as an APK (the stand-in browser, documents app and WebView): apksim's own, whose
   * subject is "apksim stand-in package". Such a package is not its namesake, so it does not name the namesake's signer:
   * an app that checks for that one is told no. Its key was not kept, so nothing else can be signed with it.
   */
  private static final String STAND_IN_CERTIFICATE =
      "MIIBejCCASCgAwIBAgIUPsKzi7BPQWqSzaAO4zOynDFUPacwCgYIKoZIzj0EAwIwIjEgMB4GA1UEAwwXYXBrc2ltIHN0YW5kLWlu"
          + "IHBhY2thZ2UwIBcNMjYxMjIyMDkzNTM3WhgPMjEyNjExMjgwOTM1MzdaMCIxIDAeBgNVBAMMF2Fwa3NpbSBzdGFuZC1pbiBwYWNr"
          + "YWdlMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE4/f/TM1LUOue2UcoeGZId/RuQ5+6LLyb6UuI5rxKpRMrFp/ZW6aUxR+cDhNr"
          + "SYE1BRFA73l3X/arKqyypoBOSqMyMDAwHQYDVR0OBBYEFPEhbihnYeMyUPNP+A1CDS3I2udvMA8GA1UdEwEB/wQFMAMBAf8wCgYI"
          + "KoZIzj0EAwIDSAAwRQIgcRPQH6EQxP+54W5/3ZE6BnKG6WGnCwFXXyDiUsqOc94CIQDBoUP0Cnot0Va3vRjO3sIf09V94jmWax0D"
          + "9CerqTa7rA==";
  /** The one asked: in Application.attachBaseContext the application has none of its own yet. */
  @RealObject private ApplicationPackageManager self;

  @Implementation
  @Override
  protected android.content.pm.InstrumentationInfo getInstrumentationInfo(android.content.ComponentName name, int flags)
      throws PackageManager.NameNotFoundException {
    var info = dev.apksim.Packages.instrumentationInfo(name);
    return info != null ? info : super.getInstrumentationInfo(name, flags);
  }

  /** The system refuses a class the app's manifest lacks. Robolectric keeps a state for any name. */
  @Implementation
  @Override
  protected void setComponentEnabledSetting(android.content.ComponentName component, int state, int flags) {
    if (isOwn(component.getPackageName()) && !declared(component)) {
      throw new IllegalArgumentException("Component class " + component.getClassName() + " does not exist in " + component.getPackageName());
    }
    super.setComponentEnabledSetting(component, state, flags);
  }

  private boolean declared(android.content.ComponentName component) {
    PackageInfo all;
    try {
      all = super.getPackageInfo(component.getPackageName(), PackageManager.GET_ACTIVITIES | PackageManager.GET_RECEIVERS
          | PackageManager.GET_SERVICES | PackageManager.GET_PROVIDERS | PackageManager.MATCH_DISABLED_COMPONENTS);
    } catch (PackageManager.NameNotFoundException e) {
      return true; // before the package is installed here: super's to answer
    }
    for (android.content.pm.ComponentInfo[] kind : new android.content.pm.ComponentInfo[][] {all.activities, all.receivers, all.services, all.providers}) {
      if (kind != null) for (android.content.pm.ComponentInfo info : kind) if (component.getClassName().equals(info.name)) return true;
    }
    return false;
  }

  @Implementation
  @Override
  protected PackageInfo getPackageInfo(String packageName, int flags) throws PackageManager.NameNotFoundException {
    syncPackageInfo(packageName);
    PackageInfo pi = super.getPackageInfo(packageName, flags);
    applySignatures(packageName, Integer.toUnsignedLong(flags), pi);
    return withoutGids(pi, flags);
  }

  /** Robolectric's list is made of the internal copies, which name no signer. */
  @Implementation
  @Override
  public java.util.List<PackageInfo> getInstalledPackages(int flags) {
    java.util.List<PackageInfo> all = super.getInstalledPackages(flags);
    for (PackageInfo pi : all) {
      applySignatures(pi.packageName, Integer.toUnsignedLong(flags), pi);
      withoutGids(pi, flags);
    }
    return all;
  }

  @Implementation(minSdk = 33)
  @Override
  protected java.util.List<PackageInfo> getInstalledPackages(
      @org.robolectric.annotation.ClassName("android.content.pm.PackageManager$PackageInfoFlags") Object flags) {
    java.util.List<PackageInfo> all = super.getInstalledPackages(flags);
    long flagBits = flags instanceof PackageManager.PackageInfoFlags pif ? pif.getValue() : 0L;
    for (PackageInfo pi : all) {
      applySignatures(pi.packageName, flagBits, pi);
      withoutGids(pi, flagBits);
    }
    return all;
  }

  private static final int MATCH_FACTORY_ONLY = 0x200000; // hidden in PackageManager

  /**
   * PackageInfo.gids is null unless GET_GIDS asks for it; Robolectric parses packages with every flag and answers with
   * them always. Obtainium's list of apps fails on one that is not null. Each answer is a copy, but for MATCH_FACTORY_ONLY,
   * which has the stored object: left as it is.
   */
  private static PackageInfo withoutGids(PackageInfo pi, long flags) {
    if (pi != null && (flags & (PackageManager.GET_GIDS | MATCH_FACTORY_ONLY)) == 0) pi.gids = null;
    return pi;
  }

  @Implementation
  @Override
  protected int checkPermission(String permission, String packageName) {
    if (isOwn(packageName)) return granted(permission);
    int guest = guestUid(packageName);
    if (guest >= 0) return RuntimeEnvironment.systemContext.checkPermission(permission, Process.myPid(), guest);
    return super.checkPermission(permission, packageName);
  }

  /**
   * As on a device: no rationale for a permission the app has, whatever gave it. The denial stays kept, so a grant that
   * lasts one session (`--permissions grant`, `grant --session`, an `install -g`) leaves the answer as it was after it.
   */
  @Implementation
  @Override
  protected boolean shouldShowRequestPermissionRationale(String permission) {
    return granted(permission) != PackageManager.PERMISSION_GRANTED
        && super.shouldShowRequestPermissionRationale(permission);
  }

  @Implementation(minSdk = 33)
  @Override
  protected PackageInfo getPackageInfo(
      String packageName,
      @org.robolectric.annotation.ClassName("android.content.pm.PackageManager$PackageInfoFlags") Object flags)
      throws PackageManager.NameNotFoundException {
    syncPackageInfo(packageName);
    PackageInfo pi = super.getPackageInfo(packageName, flags);
    long flagBits = flags instanceof PackageManager.PackageInfoFlags pif ? pif.getValue() : 0L;
    applySignatures(packageName, flagBits, pi);
    return withoutGids(pi, flagBits);
  }

  /**
   * The package that runs ads SDKs apart from their app, as Google's images name it: ActivityThread asks for it when it
   * launches an activity itself (a tab's, inside a TabActivity), and Robolectric's IPackageManager answers no such call.
   */
  @Implementation(minSdk = 33)
  protected String getSdkSandboxPackageName() {
    return "com.google.android.sdksandbox";
  }

  /**
   * Who installed a package nothing was said about: adb did, so the shell started it and no installer is named, as
   * `adb install` leaves it (Robolectric: NameNotFoundException, "not installed", the app's own package too). One given
   * by setInstallerPackageName is named. What a test set (ShadowPackageManager.setInstallSourceInfo) wins, and a
   * package that is not installed still throws.
   */
  @Implementation(minSdk = 30)
  @Override
  protected @org.robolectric.annotation.ClassName("android.content.pm.InstallSourceInfo") Object getInstallSourceInfo(
      String packageName) throws PackageManager.NameNotFoundException {
    java.util.Map<String, Object> set = org.robolectric.util.ReflectionHelpers.getStaticField(
        org.robolectric.shadows.ShadowPackageManager.class, "packageInstallSourceInfoMap");
    if (set.containsKey(packageName) || getInternalMutablePackageInfo(packageName) == null) {
      return super.getInstallSourceInfo(packageName);
    }
    return new android.content.pm.InstallSourceInfo("com.android.shell", null, null, installer(packageName), null,
        android.content.pm.PackageInstaller.PACKAGE_SOURCE_OTHER);
  }

  /** The same for the deprecated getter: null for an installed package nobody named an installer of. */
  @Implementation
  @Override
  protected String getInstallerPackageName(String packageName) {
    if (installer(packageName) == null && getInternalMutablePackageInfo(packageName) != null) return null;
    return super.getInstallerPackageName(packageName);
  }

  private static String installer(String packageName) {
    java.util.Map<String, String> set = org.robolectric.util.ReflectionHelpers.getStaticField(
        org.robolectric.shadows.ShadowPackageManager.class, "packageInstallerMap");
    return set.get(packageName);
  }

  /** By name and version: Robolectric has no such query, and its IPackageManager's null read as "not installed". */
  @Implementation(minSdk = 26)
  protected PackageInfo getPackageInfo(android.content.pm.VersionedPackage versioned, int flags)
      throws PackageManager.NameNotFoundException {
    PackageInfo pi = getPackageInfo(versioned.getPackageName(), flags);
    long version = versioned.getLongVersionCode();
    if (version != PackageManager.VERSION_CODE_HIGHEST && version != pi.getLongVersionCode()) {
      throw new PackageManager.NameNotFoundException(versioned.toString());
    }
    return pi;
  }

  @Implementation(minSdk = 33)
  protected PackageInfo getPackageInfo(android.content.pm.VersionedPackage versioned,
      @org.robolectric.annotation.ClassName("android.content.pm.PackageManager$PackageInfoFlags") Object flags)
      throws PackageManager.NameNotFoundException {
    return getPackageInfo(versioned, (int) ((PackageManager.PackageInfoFlags) flags).getValue());
  }

  /**
   * An app's icon, its own drawable or the system's default one, unless a test set one (setApplicationIcon).
   * Robolectric answers only what was set: NameNotFoundException or null for every other package, the app's own too,
   * so an app that shows its icon, or lists the installed ones, got none.
   */
  @Implementation
  @Override
  protected android.graphics.drawable.Drawable getApplicationIcon(android.content.pm.ApplicationInfo info)
      throws PackageManager.NameNotFoundException {
    java.util.Map<String, android.graphics.drawable.Drawable> set = org.robolectric.util.ReflectionHelpers.getStaticField(
        org.robolectric.shadows.ShadowPackageManager.class, "applicationIcons");
    android.graphics.drawable.Drawable icon = set.get(info.packageName);
    return icon != null ? icon : info.loadIcon(self);
  }

  @Implementation
  @Override
  protected android.graphics.drawable.Drawable getApplicationIcon(String packageName) throws PackageManager.NameNotFoundException {
    return getApplicationIcon(getApplicationInfo(packageName, 0));
  }

  /** No instant app: no cookie (Robolectric's IPackageManager throws for the question). */
  @Implementation
  protected byte[] getInstantAppCookie() {
    return new byte[0];
  }

  /** Null unless a test suspended the app with extras (setPackagesSuspended); Robolectric's IPackageManager throws here too. */
  @Implementation(minSdk = 28)
  protected android.os.Bundle getSuspendedPackageAppExtras() {
    String own = ActivityThread.currentPackageName();
    PackageSetting self = own == null ? null : getPackageSetting(own);
    android.os.PersistableBundle extras = self == null ? null : self.getSuspendedAppExtras();
    return extras == null ? null : new android.os.Bundle(extras);
  }

  @Implementation(minSdk = 28)
  protected boolean hasSigningCertificate(String packageName, byte[] certificate, int type) {
    if (type != PackageManager.CERT_INPUT_RAW_X509 && type != PackageManager.CERT_INPUT_SHA256) {
      throw new IllegalArgumentException("Unknown certificate type " + type);
    }
    if (packageName == null || certificate == null) return false;
    PackageInfo info = getInternalMutablePackageInfo(packageName);
    SigningDetails details = info == null ? null : signers(packageName, info);
    return details != null && matchesCertificate(details, certificate, type);
  }

  @Implementation(minSdk = 28)
  protected boolean hasSigningCertificate(int uid, byte[] certificate, int type) {
    if (type != PackageManager.CERT_INPUT_RAW_X509 && type != PackageManager.CERT_INPUT_SHA256) {
      throw new IllegalArgumentException("Unknown certificate type " + type);
    }
    String own = ActivityThread.currentPackageName();
    if (own == null || certificate == null) return false;
    PackageInfo self = getInternalMutablePackageInfo(own);
    int ownUid = self != null && self.applicationInfo != null ? self.applicationInfo.uid : Process.myUid();
    if (uid == ownUid || uid == Process.myUid()) {
      return hasSigningCertificate(own, certificate, type);
    }
    String[] packages = getPackagesForUid(uid);
    if (packages == null) return false;
    for (String name : packages) if (hasSigningCertificate(name, certificate, type)) return true;
    return false;
  }

  private static boolean matchesCertificate(SigningDetails details, byte[] certificate, int type) {
    return type == PackageManager.CERT_INPUT_RAW_X509
        ? details.hasCertificate(certificate)
        : details.hasSha256Certificate(certificate);
  }

  /** Robolectric answers with its internal object, so a copy is filled in. */
  @Implementation(minSdk = 18)
  @Override
  protected java.util.List<PackageInfo> getPackagesHoldingPermissions(String[] permissions, int flags) {
    java.util.List<PackageInfo> held = new java.util.ArrayList<>();
    for (PackageInfo pi : super.getPackagesHoldingPermissions(permissions, flags)) {
      PackageInfo answer = withSignatures(pi, flags, () -> signers(pi.packageName, pi));
      // Without signatures to add, the answer is the stored object, which keeps its gids for who asks for them.
      if (answer == pi && (flags & PackageManager.GET_GIDS) == 0 && pi.gids != null) answer = copyOf(pi);
      held.add(withoutGids(answer, flags));
    }
    return held;
  }

  /** Robolectric has none for these flags: its IPackageManager answers null, and the framework stopped on that. */
  @Implementation(minSdk = 33)
  protected java.util.List<PackageInfo> getPackagesHoldingPermissions(String[] permissions,
      @org.robolectric.annotation.ClassName("android.content.pm.PackageManager$PackageInfoFlags") Object flags) {
    return getPackagesHoldingPermissions(permissions, (int) ((PackageManager.PackageInfoFlags) flags).getValue());
  }

  /**
   * The archive's own certificates. For the APK of an installed package Robolectric answers with its internal object,
   * which names none, so the framework's verifier ({@link dev.apksim.ApkSignatures}) is asked here; for any other file the
   * framework's parser asks it.
   */
  @Implementation
  @Override
  protected PackageInfo getPackageArchiveInfo(String archiveFilePath, int flags) {
    PackageInfo pi = super.getPackageArchiveInfo(archiveFilePath, flags);
    if (pi == null || !java.nio.file.Files.isRegularFile(Path.of(archiveFilePath))) return pi;
    if (!wantsLegacy(flags, pi) && !wantsInfo(flags, pi)) return pi;
    SigningDetails details = loadSigningDetails(archiveFilePath);
    if (details != null) {
      try {
        details = PackageManager.getVerifiedSigningInfo(archiveFilePath, SigningInfo.VERSION_JAR).getSigningDetails();
      } catch (android.content.pm.SigningInfoException e) {
        return null;  // as for any file whose content is not what was signed
      }
    }
    SigningDetails found = details;
    return withSignatures(pi, flags, () -> found);
  }

  /** A copy with the signers asked for; PI itself when it has them. */
  private static PackageInfo withSignatures(PackageInfo pi, int flags, java.util.function.Supplier<SigningDetails> signers) {
    if (!wantsLegacy(flags, pi) && !wantsInfo(flags, pi)) return pi;
    PackageInfo copy = copyOf(pi);
    applySignatures(flags, copy, signers);
    return copy;
  }

  private static PackageInfo copyOf(PackageInfo pi) {
    android.os.Parcel parcel = android.os.Parcel.obtain();
    try {
      pi.writeToParcel(parcel, 0);
      parcel.setDataPosition(0);
      return PackageInfo.CREATOR.createFromParcel(parcel);
    } finally {
      parcel.recycle();
    }
  }

  /** From the package manager's own record: this copy holds only what the flags asked for. */
  private void applySignatures(String packageName, long flags, PackageInfo pi) {
    if (pi == null || packageName == null) return;
    applySignatures(flags, pi, () -> {
      PackageInfo record = getInternalMutablePackageInfo(packageName);
      return signers(packageName, record == null ? pi : record);
    });
  }

  private static boolean wantsLegacy(long flags, PackageInfo pi) {
    return (flags & PackageManager.GET_SIGNATURES) != 0 && pi.signatures == null;
  }

  private static boolean wantsInfo(long flags, PackageInfo pi) {
    return (flags & PackageManager.GET_SIGNING_CERTIFICATES) != 0 && pi.signingInfo == null;
  }

  private static void applySignatures(long flags, PackageInfo pi, java.util.function.Supplier<SigningDetails> signers) {
    boolean wantLegacy = wantsLegacy(flags, pi);
    boolean wantInfo = wantsInfo(flags, pi);
    if (!wantLegacy && !wantInfo) return;
    SigningDetails details = signers.get();
    Signature[] sigs = details == null ? null : details.getSignatures();
    if (sigs == null) return;
    if (wantLegacy) pi.signatures = sigs.clone();
    if (wantInfo) pi.signingInfo = new SigningInfo(details);
  }

  /**
   * Who signed this installed package. A device installs no package without a signer, so an app reads
   * {@code signingInfo} of one that is there without a null check (androidx's PackageInfoCompat.hasSignatures). In
   * order: what the package was registered with (ExternalBinders, a test), the certificate in its own APK (the app's,
   * a {@code --peer}'s), and {@link #STAND_IN_CERTIFICATE} for a package without one. Null for an APK that is not signed.
   */
  private static SigningDetails signers(String packageName, PackageInfo pi) {
    if (isOwn(packageName)) return ownSigningDetails(pi);
    if (pi.signingInfo != null) {
      SigningDetails details = pi.signingInfo.getSigningDetails();  // UNKNOWN, without signatures, for new SigningInfo()
      if (details != null && details.getSignatures() != null) return details;
    }
    if (pi.signatures != null) return signingDetails(pi.signatures, SigningInfo.VERSION_SIGNING_BLOCK_V3);
    String apk = pi.applicationInfo == null ? null : pi.applicationInfo.sourceDir;
    if (apk != null && java.nio.file.Files.isRegularFile(Path.of(apk))) return apkSigningDetails(apk);
    Signature standIn = new Signature(java.util.Base64.getDecoder().decode(STAND_IN_CERTIFICATE));
    return signingDetails(new Signature[] {standIn}, SigningInfo.VERSION_SIGNING_BLOCK_V3);
  }

  private static SigningDetails signingDetails(Signature[] sigs, int version) {
    try {
      return new SigningDetails(sigs, version);
    } catch (java.security.cert.CertificateException e) {
      System.err.println("[apksim] signing certificates: " + e);
      return null;
    }
  }

  private static SigningDetails ownSigningDetails(PackageInfo pi) {
    String apk = System.getProperty("apksim.apk");
    if ((apk == null || apk.isEmpty()) && pi.applicationInfo != null) {
      apk = pi.applicationInfo.sourceDir;
    }
    return apk == null || apk.isEmpty() ? null : apkSigningDetails(apk);
  }

  private static SigningDetails apkSigningDetails(String apk) {
    return cachedSigners.computeIfAbsent(apk, path -> new CachedSigners(loadSigningDetails(path))).details();
  }

  private static SigningDetails loadSigningDetails(String apkPath) {
    try {
      ApkSigners.Certificates parsed = ApkSigners.certificatesOf(Path.of(apkPath));
      if (parsed == null || parsed.certs().isEmpty()) return null;
      Signature[] sigs = new Signature[parsed.certs().size()];
      for (int i = 0; i < sigs.length; i++) sigs[i] = new Signature(parsed.certs().get(i));
      int version = switch (parsed.scheme()) {
        case "v3" -> SigningInfo.VERSION_SIGNING_BLOCK_V3;
        case "v2" -> SigningInfo.VERSION_SIGNING_BLOCK_V2;
        default -> SigningInfo.VERSION_JAR;
      };
      return new SigningDetails(sigs, version);
    } catch (Exception e) {
      System.err.println("[apksim] APK signing certificates: " + e);
      return null;
    }
  }

  /**
   * Every package that is installed, those apksim makes itself too, is on the internal volume: ApplicationInfo.storageUuid
   * is never null on a device, and Obtainium reads it of each one in the list.
   */
  @Override
  public void addPackage(PackageInfo info, android.content.pm.PackageStats stats) {
    if (info != null && info.applicationInfo != null && info.applicationInfo.storageUuid == null) {
      info.applicationInfo.storageUuid = android.os.storage.StorageManager.UUID_DEFAULT;
    }
    super.addPackage(info, stats);
  }

  /**
   * As after `adb install`: the app's own PackageInfo gets [millis] as firstInstallTime and lastUpdateTime where they are
   * 0 (Robolectric builds it from the manifest with both 0, so an About screen showed 12/31/69; issue 505). Set once, in
   * InstallState, so getInstalledPackages and the other copies of the internal PackageInfo see it too.
   */
  public static void stampInstallTime(android.content.Context app, long millis) {
    stampInstallTime(app, millis, millis);
  }

  public static void stampInstallTime(android.content.Context app, long firstMillis, long updateMillis) {
    PackageInfo info = ((ShadowSimPackageManager) org.robolectric.shadow.api.Shadow.extract(app.getPackageManager()))
        .getInternalMutablePackageInfo(app.getPackageName());
    if (info == null) return;
    // An app updated by `adb install` keeps the time it was first installed (Updates).
    if (info.firstInstallTime == 0) info.firstInstallTime = Long.getLong("apksim.firstInstallTime", firstMillis);
    if (info.lastUpdateTime == 0) info.lastUpdateTime = updateMillis;
  }

  /**
   * The storage folders the package manager answers are the ones the app has. A copy of the ApplicationInfo (an
   * application with {@code <meta-data>}) gets a device's own paths from ApplicationInfo.initForUser, and Robolectric
   * puts only dataDir right: its deviceProtectedDataDir was /data/user_de/0/PACKAGE, which is nowhere on the host.
   */
  public static void shareStorage(android.content.Context app) {
    PackageInfo info = ((ShadowSimPackageManager) org.robolectric.shadow.api.Shadow.extract(app.getPackageManager()))
        .getInternalMutablePackageInfo(app.getPackageName());
    android.content.pm.ApplicationInfo own = app.getApplicationInfo();
    if (info == null || info.applicationInfo == null || info.applicationInfo == own) return;
    info.applicationInfo.dataDir = own.dataDir;
    info.applicationInfo.deviceProtectedDataDir = own.deviceProtectedDataDir;
    info.applicationInfo.credentialProtectedDataDir = own.credentialProtectedDataDir;
  }

  /**
   * Whether this is the package the process runs, as it was bound: also before the app has an Application, which
   * RuntimeEnvironment.getApplication() would then make a second time, and before that one is attached to a Context.
   */
  private static boolean isOwn(String packageName) {
    return packageName != null && packageName.equals(ActivityThread.currentPackageName());
  }

  /** The uid of another app sharing this JVM with the Mac shell's desktop, or -1. */
  private static int guestUid(String packageName) {
    if (!dev.apksim.DesktopIpc.active || packageName == null || !dev.apksim.DesktopIpc.hasPackage(packageName)) return -1;
    return dev.apksim.DesktopIpc.uidOf(packageName);
  }

  private static int granted(String permission) {
    return RuntimeEnvironment.systemContext.checkPermission(permission, Process.myPid(), Process.myUid());
  }

  private void syncPackageInfo(String packageName) {
    int uid = isOwn(packageName) ? Process.myUid() : guestUid(packageName);
    if (uid < 0) return;
    PackageInfo info = getInternalMutablePackageInfo(packageName);
    if (info == null || info.requestedPermissions == null) return;
    if (info.requestedPermissionsFlags == null || info.requestedPermissionsFlags.length != info.requestedPermissions.length) {
      int[] f = new int[info.requestedPermissions.length];
      if (info.requestedPermissionsFlags != null) {
        System.arraycopy(info.requestedPermissionsFlags, 0, f, 0, Math.min(f.length, info.requestedPermissionsFlags.length));
      }
      info.requestedPermissionsFlags = f;
    }
    for (int i = 0; i < info.requestedPermissions.length; i++) {
      String p = info.requestedPermissions[i];
      if (p == null) continue;
      boolean granted = RuntimeEnvironment.systemContext.checkPermission(p, Process.myPid(), uid) == PackageManager.PERMISSION_GRANTED;
      info.requestedPermissionsFlags[i] = granted
          ? info.requestedPermissionsFlags[i] | PackageInfo.REQUESTED_PERMISSION_GRANTED
          : info.requestedPermissionsFlags[i] & ~PackageInfo.REQUESTED_PERMISSION_GRANTED;
    }
  }

  @Implementation
  @Override
  protected java.util.List<android.content.pm.ResolveInfo> queryIntentServices(android.content.Intent intent, int flags) {
    java.util.List<android.content.pm.ResolveInfo> base = super.queryIntentServices(intent, flags);
    if (!dev.apksim.ExternalBinders.hasEntries()) return base;
    return mergeExternalServices(base, dev.apksim.ExternalBinders.queryIntentServices(intent));
  }

  private static java.util.List<android.content.pm.ResolveInfo> mergeExternalServices(
      java.util.List<android.content.pm.ResolveInfo> base,
      java.util.List<android.content.pm.ResolveInfo> extra) {
    if (extra.isEmpty()) return base;
    java.util.List<android.content.pm.ResolveInfo> merged = new java.util.ArrayList<>(
        (base != null ? base.size() : 0) + extra.size());
    java.util.Set<String> seen = new java.util.LinkedHashSet<>();
    if (base != null) {
      for (android.content.pm.ResolveInfo ri : base) {
        merged.add(ri);
        if (ri != null && ri.serviceInfo != null) {
          seen.add(ri.serviceInfo.packageName + "/" + ri.serviceInfo.name);
        }
      }
    }
    for (android.content.pm.ResolveInfo ri : extra) {
      if (ri != null && ri.serviceInfo != null
          && seen.add(ri.serviceInfo.packageName + "/" + ri.serviceInfo.name)) {
        merged.add(ri);
      }
    }
    return merged;
  }

  /**
   * The resources of a package that has an APK of its own, from it: Robolectric gives the resources of the app, and empty ones for
   * every other package. By ResourcesManager, as the framework's, so they follow the device's configuration.
   */
  @Implementation
  @Override
  protected android.content.res.Resources getResourcesForApplication(android.content.pm.ApplicationInfo of)
      throws PackageManager.NameNotFoundException {
    if (of.sourceDir == null || of.packageName.equals(ActivityThread.currentPackageName()) || !new java.io.File(of.sourceDir).isFile()) {
      return super.getResourcesForApplication(of);
    }
    android.content.res.Resources own = android.app.ResourcesManager.getInstance().getResources(null, of.sourceDir, of.splitSourceDirs, null, null, null,
        null, null, android.content.res.CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO, ClassLoader.getSystemClassLoader(), null);
    if (own == null) throw new PackageManager.NameNotFoundException("Unable to open " + of.sourceDir);
    return own;
  }

  @Implementation
  @Override
  protected android.content.res.Resources getResourcesForApplication(String name) throws PackageManager.NameNotFoundException {
    return getResourcesForApplication(self.getApplicationInfo(name, 0));
  }

  @Implementation
  @Override
  protected PackageManager.Property getProperty(String name, String packageName) throws PackageManager.NameNotFoundException {
    return dev.apksim.ManifestProperties.get(self, name, packageName, null);
  }

  @Implementation
  @Override
  protected PackageManager.Property getProperty(String name, android.content.ComponentName component)
      throws PackageManager.NameNotFoundException {
    return dev.apksim.ManifestProperties.get(self, name, component.getPackageName(), component.getClassName());
  }

  @Implementation
  protected PackageManager.Property getPropertyAsUser(String name, String packageName, String className, int user)
      throws PackageManager.NameNotFoundException {
    return dev.apksim.ManifestProperties.get(self, name, packageName, className);
  }

  @Implementation
  protected java.util.List<PackageManager.Property> queryApplicationProperty(String name) {
    return queryProperty("application", name);
  }

  @Implementation
  protected java.util.List<PackageManager.Property> queryActivityProperty(String name) {
    return queryProperty("activity", name);
  }

  @Implementation
  protected java.util.List<PackageManager.Property> queryProviderProperty(String name) {
    return queryProperty("provider", name);
  }

  @Implementation
  protected java.util.List<PackageManager.Property> queryReceiverProperty(String name) {
    return queryProperty("receiver", name);
  }

  @Implementation
  protected java.util.List<PackageManager.Property> queryServiceProperty(String name) {
    return queryProperty("service", name);
  }

  /** Of the app's own package, the one an app can see here. */
  private java.util.List<PackageManager.Property> queryProperty(String kind, String name) {
    return dev.apksim.ManifestProperties.query(self, kind, name, ActivityThread.currentPackageName());
  }
}
