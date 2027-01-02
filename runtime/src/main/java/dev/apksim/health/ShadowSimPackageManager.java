package dev.apksim.health;

import android.app.ActivityThread;
import android.app.ApplicationPackageManager;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.SharedLibraryInfo;
import android.content.pm.Signature;
import android.content.pm.SigningDetails;
import android.content.pm.SigningInfo;
import android.content.pm.VersionedPackage;
import android.os.Process;
import dev.apksim.InstallState;
import dev.apksim.PermissionTable;
import dev.apksim.SystemLibraries;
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

  /**
   * The app's Application, or null until super.attachBaseContext has given it a context: before that it answers nothing.
   * The field, and not RuntimeEnvironment.getApplication(), which would create it again from inside its own creation.
   */
  private static android.app.Application application() {
    android.app.Application app = (android.app.Application) RuntimeEnvironment.application;
    return app == null || app.getBaseContext() == null ? null : app;
  }

  /** The context that asks, which is there before the Application is. */
  private android.content.Context context() {
    return org.robolectric.util.ReflectionHelpers.getField(self, "mContext");
  }

  /** The app's APK, from what the process was bound to. */
  private static Path ownApk() {
    return Path.of(bound().sourceDir);
  }

  /** What the process was bound to, there before there is an Application; null before that. */
  private static android.content.pm.ApplicationInfo bound() {
    Object data = org.robolectric.util.ReflectionHelpers.getField(ActivityThread.currentActivityThread(), "mBoundApplication");
    return data == null ? null : org.robolectric.util.ReflectionHelpers.getField(data, "appInfo");
  }

  private static String ownPackage() {
    android.app.Application app = application();
    return app != null ? app.getPackageName() : android.app.ActivityThread.currentPackageName();
  }

  private static void checkEnabledState(int state) {
    if (state < PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        || state > PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) {
      throw new IllegalArgumentException("Invalid new component state: " + state);
    }
  }

  /** The system refuses an unknown state or a class the app's manifest lacks. Robolectric keeps a state for any name. */
  @Implementation
  @Override
  protected void setComponentEnabledSetting(android.content.ComponentName component, int state, int flags) {
    checkEnabledState(state);
    if (isOwn(component.getPackageName()) && !declared(component)) {
      throw new IllegalArgumentException("Component class " + component.getClassName() + " does not exist in " + component.getPackageName());
    }
    // AOSP PackageManagerService.setEnabledSettingInternalLocked accepts only DEFAULT, ENABLED and DISABLED for a
    // component; DISABLED_USER and DISABLED_UNTIL_USED are for whole applications and leave a component unchanged.
    if (state != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        && state != PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        && state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
      return;
    }
    synchronized (dev.apksim.ComponentStates.class) {  // two threads' calls reach the file in the order they reach the map
      super.setComponentEnabledSetting(component, state, flags);
      dev.apksim.ComponentStates.changed(component, state);  // a device keeps it with the install
    }
  }

  /** Each through the one above: Robolectric wrote its map itself, past the check and the slot. All or none, as the system. */
  @Implementation(minSdk = 33)
  @Override
  protected void setComponentEnabledSettings(java.util.List<PackageManager.ComponentEnabledSetting> settings) {
    if (settings == null || settings.isEmpty()) {
      throw new IllegalArgumentException("The list of enabled settings is empty");
    }
    for (PackageManager.ComponentEnabledSetting each : settings) {
      checkEnabledState(each.getEnabledState());
    }
    if (settings.size() > 1) {
      java.util.Set<String> seenPackages = new java.util.HashSet<>();
      java.util.Set<android.content.ComponentName> seenComponents = new java.util.HashSet<>();
      java.util.Map<String, Integer> flagsByPackage = new java.util.HashMap<>();
      for (PackageManager.ComponentEnabledSetting each : settings) {
        android.content.ComponentName component = each.getComponentName();
        if (component != null) {
          String pkg = component.getPackageName();
          if (!seenComponents.add(component)) {
            throw new IllegalArgumentException("The component " + component + " is duplicated");
          }
          int flag = each.getEnabledFlags() & PackageManager.DONT_KILL_APP;
          Integer prev = flagsByPackage.putIfAbsent(pkg, flag);
          if (prev != null && prev != flag) {
            throw new IllegalArgumentException("A conflict of the DONT_KILL_APP flag between components in the package " + pkg);
          }
        } else {
          String pkg = each.getPackageName();
          if (!seenPackages.add(pkg)) {
            throw new IllegalArgumentException("The package " + pkg + " is duplicated");
          }
        }
      }
    }
    for (PackageManager.ComponentEnabledSetting each : settings) {
      android.content.ComponentName component = each.getComponentName();
      if (component != null && isOwn(component.getPackageName()) && !declared(component)) {
        throw new IllegalArgumentException("Component class " + component.getClassName() + " does not exist in " + component.getPackageName());
      }
    }
    for (PackageManager.ComponentEnabledSetting each : settings) {
      if (each.getComponentName() == null) super.setComponentEnabledSettings(java.util.List.of(each));  // Robolectric's to answer, as before
      else setComponentEnabledSetting(each.getComponentName(), each.getEnabledState(), each.getEnabledFlags());
    }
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
    return ownGids(pi, flags);
  }

  /** Robolectric's list is made of the internal copies, which name no signer. */
  @Implementation
  @Override
  public java.util.List<PackageInfo> getInstalledPackages(int flags) {
    java.util.List<PackageInfo> all = super.getInstalledPackages(flags);
    for (PackageInfo pi : all) {
      applySignatures(pi.packageName, Integer.toUnsignedLong(flags), pi);
      ownGids(pi, flags);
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
      ownGids(pi, flagBits);
    }
    return all;
  }

  private static final int MATCH_FACTORY_ONLY = 0x200000; // hidden in PackageManager
  private static final int INET_GID = 3003; // android.os.Process.INET_GID, hidden

  /**
   * PackageInfo.gids is null unless GET_GIDS asks for it; Robolectric parses packages with every flag and answers with
   * them always. Obtainium's list of apps fails on one that is not null. Asked for, they are the group of android.permission.INTERNET
   * or none, as with ART; Robolectric says 0, root's, which no app has. Each answer is a copy, but for MATCH_FACTORY_ONLY,
   * which has the stored object: left as it is.
   */
  private static PackageInfo ownGids(PackageInfo pi, long flags) {
    if (pi == null || (flags & MATCH_FACTORY_ONLY) != 0) return pi;
    if ((flags & PackageManager.GET_GIDS) == 0) pi.gids = null;
    else if (java.util.Arrays.equals(pi.gids, new int[] {0})) {
      boolean internet = pi.requestedPermissions != null
          && java.util.Arrays.asList(pi.requestedPermissions).contains(android.Manifest.permission.INTERNET);
      pi.gids = internet ? new int[] {INET_GID} : new int[0];
    }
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
    return ownGids(pi, flagBits);
  }

  // API 33 gave each call that takes flags a second form with a type of their own. The framework's int form goes through
  // it; Robolectric has both forms of some calls and only the int one of these, so the other reached its IPackageManager,
  // which throws (issue 1767). Flags that do not fit an int mean nothing to any of them.

  @Implementation(minSdk = 33)
  protected android.content.pm.ActivityInfo getActivityInfo(android.content.ComponentName component,
      PackageManager.ComponentInfoFlags flags) throws PackageManager.NameNotFoundException {
    return getActivityInfo(component, (int) flags.getValue());
  }

  @Implementation(minSdk = 33)
  protected android.content.pm.ProviderInfo getProviderInfo(android.content.ComponentName component,
      PackageManager.ComponentInfoFlags flags) throws PackageManager.NameNotFoundException {
    return getProviderInfo(component, (int) flags.getValue());
  }

  @Implementation(minSdk = 33)
  protected android.content.pm.ProviderInfo resolveContentProvider(String authority, PackageManager.ComponentInfoFlags flags) {
    return resolveContentProvider(authority, (int) flags.getValue());
  }

  @Implementation(minSdk = 33)
  protected java.util.List<android.content.pm.ProviderInfo> queryContentProviders(String process, int uid,
      PackageManager.ComponentInfoFlags flags) {
    return queryContentProviders(process, uid, (int) flags.getValue());
  }

  @Implementation(minSdk = 33)
  protected java.util.List<android.content.pm.ResolveInfo> queryIntentContentProviders(android.content.Intent intent,
      PackageManager.ResolveInfoFlags flags) {
    return queryIntentContentProviders(intent, (int) flags.getValue());
  }

  @Implementation(minSdk = 33)
  protected java.util.List<android.content.pm.ResolveInfo> queryIntentActivityOptions(android.content.ComponentName caller,
      java.util.List<android.content.Intent> specifics, android.content.Intent intent, PackageManager.ResolveInfoFlags flags) {
    return queryIntentActivityOptions(caller, specifics == null ? null : specifics.toArray(new android.content.Intent[0]), intent,
        (int) flags.getValue());
  }

  @Implementation(minSdk = 33)
  protected int[] getPackageGids(String packageName, PackageManager.PackageInfoFlags flags) throws PackageManager.NameNotFoundException {
    return getPackageGids(packageName, (int) flags.getValue());
  }

  @Implementation(minSdk = 33)
  protected java.util.List<PackageInfo> getPackagesHoldingPermissions(String[] permissions, PackageManager.PackageInfoFlags flags) {
    return getPackagesHoldingPermissions(permissions, (int) flags.getValue());
  }

  @Implementation
  @Override
  protected String[] getSystemSharedLibraryNames() {
    return dev.apksim.SystemLibraries.names();
  }

  /** The framework's getSharedLibraries come here, with an int too. */
  @Implementation(minSdk = 33)
  protected java.util.List<SharedLibraryInfo> getSharedLibrariesAsUser(PackageManager.PackageInfoFlags flags, int userId) {
    return libraries();
  }

  @Implementation(minSdk = 33)
  protected java.util.List<SharedLibraryInfo> getDeclaredSharedLibraries(String packageName, PackageManager.PackageInfoFlags flags) {
    if (granted(SystemLibraries.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
      throw new SecurityException(SystemLibraries.refusal(Process.myUid()));
    }
    return java.util.Objects.requireNonNull(packageName, "packageName cannot be null").equals("android") ? libraries() : new java.util.ArrayList<>();
  }

  /** The system's shared libraries, each with this app if it uses it. Other packages are not looked at. */
  private java.util.List<SharedLibraryInfo> libraries() {
    java.util.Set<String> used = java.util.Set.of();
    VersionedPackage own = null;
    try {
      PackageInfo info = self.getPackageInfo(ownPackage(), 0);
      own = new VersionedPackage(info.packageName, info.getLongVersionCode());
      Path apk = info.applicationInfo.sourceDir == null ? null : Path.of(info.applicationInfo.sourceDir);
      if (apk != null && java.nio.file.Files.isRegularFile(apk)) {
        used = SystemLibraries.used(SystemLibraries.declared(apk), info.applicationInfo.targetSdkVersion);
      }
    } catch (PackageManager.NameNotFoundException e) {
      // Before the app is installed here: it uses none yet.
    }
    java.util.List<SharedLibraryInfo> out = new java.util.ArrayList<>();
    for (SystemLibraries.Library library : SystemLibraries.ALL) {
      java.util.List<SharedLibraryInfo> needs = null;
      for (SystemLibraries.Library other : SystemLibraries.ALL) {
        if (!library.needs().contains(other.name())) continue;
        if (needs == null) needs = new java.util.ArrayList<>();
        needs.add(library(other, null, null));
      }
      out.add(library(library, used.contains(library.name()) ? java.util.List.of(own) : null, needs));
    }
    return out;
  }

  private static SharedLibraryInfo library(SystemLibraries.Library library, java.util.List<VersionedPackage> dependents,
      java.util.List<SharedLibraryInfo> needs) {
    return new SharedLibraryInfo(library.path(), null, null, library.name(), SharedLibraryInfo.VERSION_UNDEFINED,
        SharedLibraryInfo.TYPE_BUILTIN, new VersionedPackage("android", 0L), dependents, needs, false);
  }

  /** Its int form comes here too. The version chooses among those of a static shared library, and there is none here. */
  @Implementation(minSdk = 33)
  protected PackageInfo getPackageInfo(android.content.pm.VersionedPackage wanted, PackageManager.PackageInfoFlags flags)
      throws PackageManager.NameNotFoundException {
    return getPackageInfo(wanted.getPackageName(), flags);
  }

  /**
   * The enabled providers of [process] and [uid], or every one without a process, by initOrder as an app's own are
   * created. Robolectric answers null, which the framework never does.
   */
  @Implementation
  @Override
  protected java.util.List<android.content.pm.ProviderInfo> queryContentProviders(String process, int uid, int flags) {
    java.util.List<android.content.pm.ProviderInfo> found = new java.util.ArrayList<>();
    for (PackageInfo pi : getInstalledPackages(flags | PackageManager.GET_PROVIDERS)) {
      if (pi.providers == null) continue;
      int owner = pi.packageName.equals(ownPackage()) ? Process.myUid() : pi.applicationInfo == null ? -1 : pi.applicationInfo.uid;
      for (android.content.pm.ProviderInfo info : pi.providers) {
        if (process == null || process.equals(info.processName) && owner == uid) found.add(info);
      }
    }
    found.sort((a, b) -> Integer.compare(b.initOrder, a.initOrder));
    return found;
  }

  /**
   * What answers each of [specifics], then the others that [intent] finds, without [caller]. Robolectric answers null.
   * Not done: the system also leaves out an activity whose filter has an action that an earlier one's has.
   */
  @Implementation
  @Override
  protected java.util.List<android.content.pm.ResolveInfo> queryIntentActivityOptions(android.content.ComponentName caller,
      android.content.Intent[] specifics, android.content.Intent intent, int flags) {
    java.util.List<android.content.pm.ResolveInfo> found = new java.util.ArrayList<>(self.queryIntentActivities(intent, flags));
    int first = 0;
    for (int i = 0; specifics != null && i < specifics.length; i++) {
      android.content.pm.ResolveInfo one = specifics[i] == null ? null : self.resolveActivity(specifics[i], flags);
      if (one == null) continue;
      android.content.ComponentName name = one.getComponentInfo().getComponentName();
      for (int j = found.size() - 1; j >= first; j--) {
        if (found.get(j).getComponentInfo().getComponentName().equals(name)) found.remove(j);
      }
      one.specificIndex = i;
      found.add(first++, one);
    }
    found.removeIf(info -> info.getComponentInfo().getComponentName().equals(caller));
    return found;
  }

  /** The ids PackageInfo has with GET_GIDS. Robolectric answers none, for a package that is not installed too. */
  @Implementation
  @Override
  protected int[] getPackageGids(String packageName, int flags) throws PackageManager.NameNotFoundException {
    int[] gids = getPackageInfo(packageName, flags | PackageManager.GET_GIDS).gids;
    return gids == null ? new int[0] : gids;
  }

  @Implementation
  @Override
  protected int[] getPackageGids(String packageName) throws PackageManager.NameNotFoundException {
    return getPackageGids(packageName, 0);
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

  private static volatile byte[] cookie = new byte[0];

  /** An app that is not an instant one has a cookie too. This one is gone at the next launch. */
  @Implementation
  protected byte[] getInstantAppCookie() {
    return cookie.clone();
  }

  @Implementation
  protected void updateInstantAppCookie(byte[] to) {
    int max = self.getInstantAppCookieMaxBytes();
    if (to != null && to.length > max) throw new IllegalArgumentException("instant cookie longer than " + max);
    cookie = to == null ? new byte[0] : to.clone();
  }

  @Implementation
  protected boolean setInstantAppCookie(byte[] to) {
    if (to != null && to.length > self.getInstantAppCookieMaxBytes()) return false;
    updateInstantAppCookie(to);
    return true;
  }

  /** Null unless a test suspended the app with extras (setPackagesSuspended); Robolectric's IPackageManager throws here too. */
  @Implementation(minSdk = 28)
  protected android.os.Bundle getSuspendedPackageAppExtras() {
    String own = ActivityThread.currentPackageName();
    PackageSetting self = own == null ? null : getPackageSetting(own);
    android.os.PersistableBundle extras = self == null ? null : self.getSuspendedAppExtras();
    return extras == null ? null : new android.os.Bundle(extras);
  }

  // The rest of the public calls that reached Robolectric's IPackageManager, which throws (issue 1794). What the system says
  // is from ComputerEngine, PackageManagerService and PackageArchiver of android-17.0.0_r1. PackageManagerCallsTest finds the next.

  /** An installed package that this app sees, or null. */
  private android.content.pm.ApplicationInfo installed(String packageName) {
    try {
      return self.getApplicationInfo(java.util.Objects.requireNonNull(packageName), 0);
    } catch (PackageManager.NameNotFoundException e) {
      return null;
    }
  }

  private android.content.pm.ApplicationInfo target(String packageName, String unknown) {
    android.content.pm.ApplicationInfo info = installed(packageName);
    if (info == null) throw new IllegalArgumentException(unknown + packageName);
    return info;
  }

  @Implementation(minSdk = 33)
  protected boolean canPackageQuery(String source, String target) throws PackageManager.NameNotFoundException {
    return canPackageQuery(source, new String[] {java.util.Objects.requireNonNull(target)})[0];
  }

  /**
   * This app sees what it is shown, and another with a target below 30 sees all. What a later one sees is not known here, as its
   * {@code <queries>} are not read, so that stays unsupported.
   */
  @Implementation(minSdk = 34)
  protected boolean[] canPackageQuery(String source, String[] targets) throws PackageManager.NameNotFoundException {
    android.content.pm.ApplicationInfo from = installed(source);
    boolean known = from != null;
    for (String target : targets) known &= installed(target) != null;
    if (!known) {
      throw new PackageManager.NameNotFoundException("Package(s) " + source + " and/or " + java.util.Arrays.toString(targets) + " not found.");
    }
    boolean[] seen = new boolean[targets.length];
    for (int i = 0; i < targets.length; i++) {
      seen[i] = source.equals(ownPackage()) || source.equals(targets[i]) || from.targetSdkVersion < 30;
      if (!seen[i]) throw new UnsupportedOperationException("sorry, not supporting canPackageQuery for another app (" + source + ") yet!");
    }
    return seen;
  }

  @Implementation(minSdk = 31)
  protected int getTargetSdkVersion(String packageName) throws PackageManager.NameNotFoundException {
    return self.getApplicationInfo(packageName, 0).targetSdkVersion;
  }

  @Implementation(minSdk = 35)
  protected boolean isPackageStopped(String packageName) throws PackageManager.NameNotFoundException {
    return (self.getApplicationInfo(packageName, 0).flags & android.content.pm.ApplicationInfo.FLAG_STOPPED) != 0;
  }

  /** No app here has a uid in the Private Compute Core. */
  @Implementation(minSdk = 37)
  protected int getAppUidForPrivateComputeCoreUid(int uid) {
    return Process.INVALID_UID;
  }

  /** By package: in a shared JVM each app asks from its own context and has its own groups. */
  private static final java.util.Map<String, dev.apksim.MimeGroups> mimeGroups = new java.util.HashMap<>();

  /** Between tests, which each have the app installed anew. */
  public static void resetSim() {
    synchronized (ShadowSimPackageManager.class) {
      mimeGroups.clear();
      addedPermissions = null;
    }
    cookie = new byte[0];
  }

  private dev.apksim.MimeGroups mimeGroups() {
    String pkg = context().getPackageName();
    synchronized (ShadowSimPackageManager.class) {
      return mimeGroups.computeIfAbsent(pkg, this::readMimeGroups);
    }
  }

  private dev.apksim.MimeGroups readMimeGroups(String pkg) {
    Path apk = pkg.equals(ownPackage()) ? ownApk() : Path.of(context().getApplicationInfo().sourceDir);
    return new dev.apksim.MimeGroups(apk, pkg, component -> {
      for (String kind : new String[] {"activityFilters", "serviceFilters", "receiverFilters", "providerFilters"}) {
        java.util.Map<android.content.ComponentName, java.util.List<android.content.IntentFilter>> all =
            org.robolectric.util.ReflectionHelpers.getStaticField(org.robolectric.shadows.ShadowPackageManager.class, kind);
        if (all.containsKey(component)) return all.get(component);
      }
      return java.util.List.of();
    });
  }

  @Implementation(minSdk = 30)
  protected java.util.Set<String> getMimeGroup(String group) {
    java.util.Set<String> types = mimeGroups().get(group);
    if (types == null) throw new IllegalArgumentException("Unknown MIME group " + group + " for package " + context().getPackageName());
    return new android.util.ArraySet<>(types);
  }

  @Implementation(minSdk = 30)
  protected void setMimeGroup(String group, java.util.Set<String> types) {
    for (String type : types) {
      if (type.length() > 255) throw new IllegalArgumentException("MIME type length exceeds 255 characters");
    }
    if (getMimeGroup(group).equals(types)) return;
    if (types.size() > 500) {
      throw new IllegalStateException("Max limit on MIME types for MIME group " + group + " exceeded for package " + context().getPackageName());
    }
    mimeGroups().set(group, types);
  }

  @Implementation(minSdk = 31)
  protected void requestChecksums(String packageName, boolean includeSplits, int required,
      java.util.List<java.security.cert.Certificate> trustedInstallers, PackageManager.OnChecksumsReadyListener listener)
      throws java.security.cert.CertificateEncodingException, PackageManager.NameNotFoundException {
    java.util.Objects.requireNonNull(packageName);
    java.util.Objects.requireNonNull(listener);
    if (trustedInstallers != PackageManager.TRUST_ALL && trustedInstallers != PackageManager.TRUST_NONE) {
      if (trustedInstallers.isEmpty()) {
        throw new IllegalArgumentException("trustedInstallers has to be one of TRUST_ALL/TRUST_NONE or a non-empty list of certificates.");
      }
      for (java.security.cert.Certificate each : trustedInstallers) each.getEncoded();
    }
    android.content.pm.ApplicationInfo info = self.getApplicationInfo(packageName, 0);
    java.util.Map<String, String> files = new java.util.LinkedHashMap<>();
    files.put(null, info.sourceDir);
    for (int i = 0; includeSplits && info.splitNames != null && i < info.splitNames.length; i++) {
      files.put(info.splitNames[i], info.splitSourceDirs[i]);
    }
    Thread thread = new Thread(() -> {
      java.util.List<android.content.pm.ApkChecksum> found = new java.util.ArrayList<>();
      files.forEach((split, file) -> {
        try {
          if (file != null) { // null for a package apksim stands in for
            dev.apksim.ApkDigests.of(Path.of(file), required, android.os.Build.VERSION.SDK_INT)
                .forEach((type, value) -> found.add(new android.content.pm.ApkChecksum(split, type, value)));
          }
        } catch (java.io.IOException | RuntimeException e) {
          System.err.println("[apksim] checksums of " + file + ": " + e); // the system leaves the file out too
        }
      });
      listener.onChecksumsReady(found);
    }, "apksim-checksums");
    thread.setDaemon(true);
    thread.start();
  }

  @Implementation
  protected void setApplicationCategoryHint(String packageName, int category) {
    target(packageName, "Unknown target package ");
    if (!ownPackage().equals(installer(packageName))) {
      throw new IllegalArgumentException("Calling package " + ownPackage() + " is not installer for " + packageName);
    }
    getInternalMutablePackageInfo(packageName).applicationInfo.category = category;
  }

  private java.util.List<android.content.pm.ResolveInfo> mainActivities(String packageName) {
    return self.queryIntentActivities(new android.content.Intent(android.content.Intent.ACTION_MAIN)
        .addCategory(android.content.Intent.CATEGORY_LAUNCHER).setPackage(packageName), 0);
  }

  /** What a store installed that can bring the app back. What adb installed has no installer, so it cannot be. */
  @Implementation(minSdk = 35)
  protected boolean isAppArchivable(String packageName) throws PackageManager.NameNotFoundException {
    android.content.pm.ApplicationInfo info = installed(packageName);
    if (info == null) throw new PackageManager.NameNotFoundException("Package " + packageName + " not found.");
    int system = android.content.pm.ApplicationInfo.FLAG_SYSTEM | android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
    String installer = installer(packageName);
    return (info.flags & system) == 0 && installer != null && !self.queryBroadcastReceivers(
        new android.content.Intent(android.content.Intent.ACTION_UNARCHIVE_PACKAGE).setPackage(installer), 0).isEmpty()
        && !mainActivities(packageName).isEmpty();
  }

  /** What an archive of the package would keep, of one that is installed too. */
  @Implementation(minSdk = 35)
  protected android.content.pm.ArchivedPackageInfo getArchivedPackage(String packageName) {
    if (installed(packageName) == null) return null;
    java.util.List<android.content.pm.ArchivedActivityInfo> activities = new java.util.ArrayList<>();
    int size = context().getSystemService(android.app.ActivityManager.class).getLauncherLargeIconSize();
    for (android.content.pm.ResolveInfo each : mainActivities(packageName)) {
      android.content.pm.ActivityInfo info = each.activityInfo;
      android.content.pm.ArchivedActivityInfo one =
          new android.content.pm.ArchivedActivityInfo(info.loadLabel(self).toString(), info.getComponentName());
      if (info.getIconResource() != 0) {
        one.setIcon(new android.graphics.drawable.BitmapDrawable(null,
            android.content.pm.ArchivedActivityInfo.drawableToBitmap(info.loadIcon(self), size)));
      }
      activities.add(one);
    }
    if (activities.isEmpty()) throw new IllegalArgumentException("Package does not have a main activity");
    PackageInfo info;
    try {
      info = self.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES);
    } catch (PackageManager.NameNotFoundException e) {
      return null;
    }
    SigningInfo signers = info.signingInfo == null ? new SigningInfo(SigningDetails.UNKNOWN) : info.signingInfo;
    return new android.content.pm.ArchivedPackageInfo(packageName, signers, activities)
        .setVersionCode(info.versionCode)
        .setVersionCodeMajor(info.versionCodeMajor)
        .setTargetSdkVersion(info.applicationInfo.targetSdkVersion)
        .setDefaultToDeviceProtectedStorage(String.valueOf(info.applicationInfo.isDefaultToDeviceProtectedStorage()))
        .setRequestLegacyExternalStorage(String.valueOf(info.applicationInfo.hasRequestedLegacyExternalStorage()))
        .setUserDataFragile(String.valueOf(info.applicationInfo.hasFragileUserData()));
  }

  /** It names no activity for a package without one, or one that is not there, and sending it fails then. */
  @Implementation(minSdk = 33)
  protected android.content.IntentSender getLaunchIntentSenderForPackage(String packageName) {
    android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_MAIN)
        .addCategory(android.content.Intent.CATEGORY_INFO).setPackage(java.util.Objects.requireNonNull(packageName));
    java.util.List<android.content.pm.ResolveInfo> found = self.queryIntentActivities(intent, 0);
    if (found.isEmpty()) {
      intent.removeCategory(android.content.Intent.CATEGORY_INFO);
      found = self.queryIntentActivities(intent.addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0);
    }
    intent.setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
    if (!found.isEmpty()) intent.setPackage(null).setComponent(found.get(0).activityInfo.getComponentName());
    android.app.PendingIntent made = android.app.PendingIntent.getActivity(
        context(), 1, intent, android.app.PendingIntent.FLAG_IMMUTABLE);
    android.content.IntentSender sender = made.getIntentSender();
    if (found.isEmpty()) made.cancel();
    return sender;
  }

  /** No package has an update owner here, and the system returns then. */
  @Implementation(minSdk = 34)
  protected void relinquishUpdateOwnership(String packageName) {
    target(packageName, "Unknown target package: ");
  }

  // Permissions, their groups, instrumentations and APK files (issue 1813). What a test set with Robolectric's own calls
  // (addPermissionInfo, addPermissionGroupInfo, setPackageArchiveInfo) wins.

  private static <T> java.util.Map<String, T> setByTest(String field) {
    return org.robolectric.util.ReflectionHelpers.getStaticField(org.robolectric.shadows.ShadowPackageManager.class, field);
  }

  /** The app's target SDK: install-time grants ask for a permission before there is an Application. */
  private static int boundTargetSdk() {
    android.content.pm.ApplicationInfo info = bound();
    return info == null ? android.os.Build.VERSION.SDK_INT : info.targetSdkVersion;
  }

  private static android.content.pm.PermissionInfo platformPermission(PermissionTable.Item item) {
    android.content.pm.PermissionInfo info = new android.content.pm.PermissionInfo();
    describe(info, item);
    info.group = item.group();
    info.descriptionRes = item.description();
    info.flags = item.flags() | PermissionTable.INSTALLED;
    info.protectionLevel = item.level(boundTargetSdk());
    return info;
  }

  private static android.content.pm.PermissionGroupInfo platformGroup(PermissionTable.Item item) {
    android.content.pm.PermissionGroupInfo info = new android.content.pm.PermissionGroupInfo();
    describe(info, item);
    info.descriptionRes = item.description();
    info.priority = item.priority();
    info.flags = item.flags();
    return info;
  }

  private static void describe(android.content.pm.PackageItemInfo info, PermissionTable.Item item) {
    info.name = item.name();
    info.packageName = "android";
    info.labelRes = item.label();
    info.icon = item.icon();
  }

  /** Robolectric has no package "android", whose resources name the platform's permissions. */
  @Implementation
  @Override
  protected CharSequence getText(String packageName, int id, android.content.pm.ApplicationInfo info) {
    CharSequence text = super.getText(packageName, id, info);
    return text == null && info == null && "android".equals(packageName) ? android.content.res.Resources.getSystem().getText(id, null) : text;
  }

  @Implementation
  @Override
  protected android.graphics.drawable.Drawable getDrawable(String packageName, int id, android.content.pm.ApplicationInfo info) {
    android.graphics.drawable.Drawable picture = super.getDrawable(packageName, id, info);
    if (picture != null || info != null || !"android".equals(packageName)) return picture;
    try {
      return android.content.res.Resources.getSystem().getDrawable(id, null);
    } catch (android.content.res.Resources.NotFoundException e) {
      return null;
    }
  }

  /** Robolectric has three of the platform's as samples. */
  @Implementation
  @Override
  protected android.content.pm.PermissionInfo getPermissionInfo(String name, int flags) throws PackageManager.NameNotFoundException {
    if (setByTest("extraPermissions").containsKey(name)) return super.getPermissionInfo(name, flags);
    PermissionTable.Item item = InstallState.platformPermissions().permissions.get(name);
    if (item != null) return platformPermission(item);
    android.content.pm.PermissionInfo added = addedPermissions == null ? null : addedPermissions.get(name);
    if (added != null) return new android.content.pm.PermissionInfo(added);
    android.content.pm.PermissionInfo info = super.getPermissionInfo(name, flags);
    info.flags |= PermissionTable.INSTALLED;
    return info;
  }

  @Implementation
  @Override
  protected java.util.List<android.content.pm.PermissionGroupInfo> getAllPermissionGroups(int flags) {
    java.util.Map<String, android.content.pm.PermissionGroupInfo> found = new java.util.LinkedHashMap<>();
    InstallState.platformPermissions().groups.forEach((name, item) -> found.put(name, platformGroup(item)));
    for (android.content.pm.PermissionGroupInfo each : super.getAllPermissionGroups(flags)) {
      if (setByTest("permissionGroups").containsKey(each.name)) found.put(each.name, each);
    }
    return new java.util.ArrayList<>(found.values());
  }

  @Implementation
  @Override
  protected android.content.pm.PermissionGroupInfo getPermissionGroupInfo(String name, int flags) throws PackageManager.NameNotFoundException {
    for (android.content.pm.PermissionGroupInfo each : getAllPermissionGroups(flags)) if (each.name.equals(name)) return each;
    throw new PackageManager.NameNotFoundException(name);
  }

  /** Those whose declaration names the group, which for the platform's is not the one that a phone shows them in. */
  @Implementation
  @Override
  protected java.util.List<android.content.pm.PermissionInfo> queryPermissionsByGroup(String group, int flags)
      throws PackageManager.NameNotFoundException {
    if (group != null) getPermissionGroupInfo(group, 0);
    java.util.Set<String> names = new java.util.LinkedHashSet<>(InstallState.platformPermissions().permissions.keySet());
    for (PackageInfo each : self.getInstalledPackages(PackageManager.GET_PERMISSIONS)) {
      if (each.permissions != null) for (android.content.pm.PermissionInfo one : each.permissions) names.add(one.name);
    }
    if (addedPermissions != null) for (android.content.pm.PermissionInfo one : addedPermissions.all()) names.add(one.name);
    names.addAll(setByTest("extraPermissions").keySet());
    java.util.List<android.content.pm.PermissionInfo> found = new java.util.ArrayList<>();
    for (String name : names) {
      android.content.pm.PermissionInfo info = getPermissionInfo(name, flags);
      if (java.util.Objects.equals(info.group, group)) found.add(info);
    }
    return found;
  }

  @Implementation(minSdk = 31)
  @Override
  protected void getPlatformPermissionsForGroup(String group, java.util.concurrent.Executor executor,
      java.util.function.Consumer<java.util.List<String>> callback) {
    java.util.List<String> names = PermissionTable.inGroup(group);
    java.util.Map<String, android.content.pm.PermissionInfo> set = setByTest("extraPermissions");
    set.forEach((name, info) -> {
      names.remove(name);
      if (name.startsWith("android.permission.") && java.util.Objects.equals(info.group, group)) names.add(name);
    });
    executor.execute(() -> callback.accept(names));
  }

  @Implementation(minSdk = 31)
  @Override
  protected void getGroupOfPlatformPermission(String permission, java.util.concurrent.Executor executor,
      java.util.function.Consumer<String> callback) {
    if (setByTest("extraPermissions").containsKey(permission)) super.getGroupOfPlatformPermission(permission, executor, callback);
    else executor.execute(() -> callback.accept(PermissionTable.groupOf(permission)));
  }

  /** What addPermission made. It is gone at the next launch, where a device keeps it. */
  private static volatile PermissionTable.Added<android.content.pm.PermissionInfo> addedPermissions;

  private static synchronized PermissionTable.Added<android.content.pm.PermissionInfo> addedPermissions() {
    if (addedPermissions == null) {
      PermissionTable own;
      try {
        own = InstallState.permissions(ownApk());
      } catch (java.io.IOException e) {
        System.err.println("[apksim] the manifest's permissions: " + e);
        own = new PermissionTable(value -> 0);
      }
      addedPermissions = new PermissionTable.Added<>(own, Process.myUid());
    }
    return addedPermissions;
  }

  @Implementation
  @Override
  protected boolean addPermission(android.content.pm.PermissionInfo info) {
    android.content.pm.PermissionInfo made = new android.content.pm.PermissionInfo(info);
    made.packageName = ownPackage();
    made.protectionLevel = PermissionTable.level(info.protectionLevel);
    made.flags |= PermissionTable.INSTALLED;
    return addedPermissions().add(info.name, info.labelRes, info.nonLocalizedLabel, info.nonLocalizedDescription, made);
  }

  @Implementation
  @Override
  protected boolean addPermissionAsync(android.content.pm.PermissionInfo info) {
    return addPermission(info);
  }

  @Implementation
  @Override
  protected void removePermission(String name) {
    addedPermissions().remove(name);
  }

  @Implementation(minSdk = 29)
  protected java.util.Set<String> getWhitelistedRestrictedPermissions(String packageName, int lists) {
    PermissionTable.allowlist(packageName, lists, name -> installed(name) != null);
    return new android.util.ArraySet<>();
  }

  @Implementation(minSdk = 29)
  protected boolean addWhitelistedRestrictedPermission(String packageName, String permission, int lists) {
    return changeAllowlist(packageName, permission, lists, true);
  }

  @Implementation(minSdk = 29)
  protected boolean removeWhitelistedRestrictedPermission(String packageName, String permission, int lists) {
    return changeAllowlist(packageName, permission, lists, false);
  }

  private boolean changeAllowlist(String packageName, String permission, int lists, boolean add) {
    PermissionTable.allowlist(packageName, permission, name -> {
      try {
        return new PermissionTable.Item(name, null, 0, 0, getPermissionInfo(name, 0).flags, 0, 0, 0, null);
      } catch (PackageManager.NameNotFoundException e) {
        return null;
      }
    }, lists, add, name -> installed(name) != null);
    return false;
  }

  @Implementation(minSdk = 30)
  protected boolean setAutoRevokeWhitelisted(String packageName, boolean to) {
    throw PermissionTable.autoRevoke(packageName);
  }

  @Implementation(minSdk = 30)
  protected boolean isAutoRevokeWhitelisted(String packageName) {
    throw PermissionTable.autoRevoke(packageName);
  }

  /** The test APK's that is run, and those of adb's: AndroidJUnitRunner reads its own before it parses the command line. */
  @Implementation
  @Override
  protected java.util.List<android.content.pm.InstrumentationInfo> queryInstrumentation(String targetPackage, int flags) {
    java.util.List<Path> apks = new java.util.ArrayList<>(dev.apksim.Packages.instrumentationApks());
    android.app.Application app = application();
    if (app != null && app.getApplicationInfo().sourceDir != null) apks.add(Path.of(app.getApplicationInfo().sourceDir));
    java.util.List<android.content.pm.InstrumentationInfo> found = new java.util.ArrayList<>();
    for (Path apk : apks) {
      PackageInfo info = self.getPackageArchiveInfo(apk.toString(), PackageManager.GET_INSTRUMENTATION | flags & PackageManager.GET_META_DATA);
      if (info == null || info.instrumentation == null) continue;
      for (android.content.pm.InstrumentationInfo each : info.instrumentation) {
        if (targetPackage == null || targetPackage.equals(each.targetPackage)) found.add(each);
      }
    }
    return found;
  }

  @Implementation
  @Override
  protected android.content.pm.InstrumentationInfo getInstrumentationInfo(android.content.ComponentName name, int flags)
      throws PackageManager.NameNotFoundException {
    for (android.content.pm.InstrumentationInfo each : queryInstrumentation(null, flags)) {
      if (name.getPackageName().equals(each.packageName) && name.getClassName().equals(each.name)) return each;
    }
    throw new PackageManager.NameNotFoundException(name.toString());
  }

  /** The framework reads a file that is there. Robolectric has the stored PackageInfo for an installed one, whatever the flags. */
  @Override
  protected PackageInfo getShadowPackageArchiveInfo(String path, int flags) {
    return !setByTest("packageArchiveInfo").containsKey(path) && new java.io.File(path).isFile() ? null
        : super.getShadowPackageArchiveInfo(path, flags);
  }

  /** From a copy, by its path: Robolectric's asset code finds nothing in an open file. */
  @Implementation(minSdk = 37)
  protected <T> T parseAndroidManifest(android.os.ParcelFileDescriptor apk,
      java.util.function.Function<android.content.res.XmlResourceParser, T> parser) throws java.io.IOException {
    java.util.Objects.requireNonNull(apk, "apkFileDescriptor cannot be null");
    java.util.Objects.requireNonNull(parser, "parserFunction cannot be null");
    Path copy = java.nio.file.Files.createTempFile("apksim-", ".apk");
    // Not closed, as that would close the app's. Its position stays too.
    java.nio.channels.FileChannel from = new java.io.FileInputStream(apk.getFileDescriptor()).getChannel();
    try (java.nio.channels.FileChannel to = java.nio.channels.FileChannel.open(copy, java.nio.file.StandardOpenOption.WRITE)) {
      for (long at = 0, n; (n = from.transferTo(at, Long.MAX_VALUE - at, to)) > 0; ) at += n;
      return self.parseAndroidManifest(copy.toFile(), parser);
    } catch (java.io.FileNotFoundException e) {
      throw e;
    } catch (java.io.IOException e) {
      throw new java.io.IOException("Failed to load asset path " + apk + " from fd " + apk.getFd());
    } finally {
      java.nio.file.Files.deleteIfExists(copy);
    }
  }

  // Hidden calls that a device lets any app reach by reflection.

  /** The system's handle of this app's signing keys: a KeySet is only that. */
  private static final android.os.IBinder SIGNING_KEYS = new android.os.Binder();

  @Implementation
  protected android.content.pm.KeySet getSigningKeySet(String packageName) {
    target(java.util.Objects.requireNonNull(packageName), "Unknown package: ");
    if (!packageName.equals(ownPackage())) throw new SecurityException("May not access signing KeySet of other apps.");
    return new android.content.pm.KeySet(SIGNING_KEYS);
  }

  /** The manifest's {@code <key-sets>} are not read, so there is none. */
  @Implementation
  protected android.content.pm.KeySet getKeySetByAlias(String packageName, String alias) {
    java.util.Objects.requireNonNull(alias);
    target(java.util.Objects.requireNonNull(packageName), "Unknown package: ");
    throw new IllegalArgumentException("Unknown KeySet alias: " + alias + ", aliases = {}");
  }

  @Implementation
  protected boolean isSignedBy(String packageName, android.content.pm.KeySet keys) {
    java.util.Objects.requireNonNull(keys);
    target(java.util.Objects.requireNonNull(packageName), "Unknown package: ");
    return keys.getToken() == SIGNING_KEYS && (packageName.equals(ownPackage())
        || self.checkSignatures(ownPackage(), packageName) == PackageManager.SIGNATURE_MATCH);
  }

  @Implementation
  protected boolean isSignedByExactly(String packageName, android.content.pm.KeySet keys) {
    return isSignedBy(packageName, keys);
  }

  /** An ordinary app may not choose what opens an intent, in any form of the call. Robolectric let it. */
  private void enforcePreferred() {
    context().enforceCallingOrSelfPermission("android.permission.SET_PREFERRED_APPLICATIONS", null);
  }

  @Implementation
  @Override
  public void addPreferredActivity(android.content.IntentFilter filter, int match, android.content.ComponentName[] set,
      android.content.ComponentName activity) {
    enforcePreferred();
    super.addPreferredActivity(filter, match, set, activity);
  }

  @Implementation
  @Override
  protected void replacePreferredActivity(android.content.IntentFilter filter, int match, android.content.ComponentName[] set,
      android.content.ComponentName activity) {
    enforcePreferred();
    super.replacePreferredActivity(filter, match, set, activity);
  }

  @Implementation
  protected void addPreferredActivityAsUser(android.content.IntentFilter filter, int match, android.content.ComponentName[] set,
      android.content.ComponentName activity, int user) {
    addPreferredActivity(filter, match, set, activity);
  }

  @Implementation
  protected void replacePreferredActivityAsUser(android.content.IntentFilter filter, int match, android.content.ComponentName[] set,
      android.content.ComponentName activity, int user) {
    replacePreferredActivity(filter, match, set, activity);
  }

  // There is one user. Robolectric has these with int flags only, where two of them always answer null and one is always empty.
  // Those with a UserHandle come here too.

  @Implementation
  @Override
  protected java.util.List<android.content.pm.ResolveInfo> queryBroadcastReceiversAsUser(android.content.Intent intent, int flags, int user) {
    return self.queryBroadcastReceivers(intent, flags);
  }

  @Implementation(minSdk = 33)
  protected java.util.List<android.content.pm.ResolveInfo> queryBroadcastReceiversAsUser(
      android.content.Intent intent, PackageManager.ResolveInfoFlags flags, int user) {
    return self.queryBroadcastReceivers(intent, (int) flags.getValue());
  }

  @Implementation(minSdk = 33)
  protected java.util.List<android.content.pm.ResolveInfo> queryIntentServicesAsUser(
      android.content.Intent intent, PackageManager.ResolveInfoFlags flags, int user) {
    return self.queryIntentServices(intent, (int) flags.getValue());
  }

  @Implementation
  @Override
  protected java.util.List<android.content.pm.ResolveInfo> queryIntentContentProvidersAsUser(android.content.Intent intent, int flags, int user) {
    return self.queryIntentContentProviders(intent, flags);
  }

  @Implementation(minSdk = 33)
  protected java.util.List<android.content.pm.ResolveInfo> queryIntentContentProvidersAsUser(
      android.content.Intent intent, PackageManager.ResolveInfoFlags flags, int user) {
    return self.queryIntentContentProviders(intent, (int) flags.getValue());
  }

  @Implementation
  @Override
  protected android.content.pm.ProviderInfo resolveContentProviderAsUser(String authority, int flags, int user) {
    return self.resolveContentProvider(authority, flags);
  }

  @Implementation(minSdk = 33)
  protected android.content.pm.ProviderInfo resolveContentProviderAsUser(String authority, PackageManager.ComponentInfoFlags flags, int user) {
    return self.resolveContentProvider(authority, (int) flags.getValue());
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
      held.add(ownGids(answer, flags));
    }
    return held;
  }

  /**
   * The archive's own certificates, verified by the framework's verifier ({@link dev.apksim.ApkSignatures}): null for a
   * file whose content is not what was signed, an installed package's own APK as well.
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
    return "android".equals(name) ? android.content.res.Resources.getSystem() : getResourcesForApplication(self.getApplicationInfo(name, 0));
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
