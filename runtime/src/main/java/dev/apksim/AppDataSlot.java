package dev.apksim;

import java.nio.file.Files;
import java.nio.file.Path;
import org.robolectric.RuntimeEnvironment;

/**
 * The data slot of a running instance: the app's data folder and what the device keeps beside it ({@link SlotDevice}),
 * in place before the app has any object, as on a device, where they are there before its process starts. What the
 * Application's constructor, {@code attachBaseContext} and the providers read is what the last launch left, and what
 * they write is kept.
 *
 * <p>scripts/relocate-libs.java calls {@link #beforeApplication} from Robolectric's {@code AndroidTestEnvironment}, once
 * it has made the temp folder this replaces by a link. The link was made just before {@code Application.onCreate}, which
 * deleted what the app had written until then; a thread of the app writing there meanwhile ended the launch.
 */
public final class AppDataSlot {
  private AppDataSlot() {}

  private static volatile Path dir;

  /** The slot this instance holds, or null: before the app starts, in a test run and in a standby's warm-up. */
  static Path dir() {
    return dir;
  }

  /** Only the default process may replace a shared device file from its in-memory snapshot. */
  public static boolean ownsDeviceState() {
    return dir != null && !AppProcesses.other();
  }

  /** From Robolectric, before the app's Application is made: nothing in a test run or a standby's warm-up (no APK). */
  public static void beforeApplication() {
    if (dir != null || TestActivities.testRun() || System.getProperty("apksim.package") == null) return;
    try {
      take();
      PhoneProfile.slotTaken();
    } catch (Exception e) {
      throw new IllegalStateException("app data slot", e);
    }
  }

  /**
   * Once the package manager has the app and before any of its code runs (AppBinding.bound): what installing it left
   * (InstallState). Test runs too, but not for the runner's probe, nor in a standby's warm-up (no APK).
   */
  static void packageInstalled() {
    if (System.getProperty("apksim.package") == null || TestActivities.testRun() && RunnerApplication.probing) return;
    InstallState.beforeApplication();
    ComponentStates.load();
    PersistedJobs.load();
    // am force-stop: its jobs are cancelled here, in the process it starts, before any of the app's code.
    if (Restarts.stopId() != null) {
      ShadowSimJobScheduler.cancelForPackage(System.getProperty("apksim.package"));
      PersistedJobs.flush();
    }
  }

  private static void take() throws Exception {
    String pkg = System.getProperty("apksim.package");
    Path data = Storage.dataDir(Path.of(System.getProperty("apksim.cacheRoot")), pkg);
    // --fresh: start as a just-installed app (as `ctl.py erase` would, but for the slot this instance holds).
    // Not when the app restarted its process (Restarts): it comes back to the data it just wrote.
    boolean fresh = Boolean.getBoolean("apksim.fresh") && !Restarts.restarted();
    // --avd-wipe ID: Android Studio's Wipe Data of the AVD this instance is (scripts/avd.sh). Every start passes the last
    // id; a slot whose record is another id still has the data from before the wipe.
    Path wiped = Host.avdWipeMarker(pkg, data);
    if (Host.avdWipeDue(wiped)) fresh = true;
    if (AppProcesses.other()) fresh = false;  // the default process owns this live slot
    if (fresh) Storage.clearDataDir(data);
    // The slot's /sdcard and Settings values, as a device has them at app start.
    SlotDevice.take(data, fresh);
    if (fresh && wiped != null) {  // only now: a launch that fails before this leaves the wipe to the next one
      Files.createDirectories(wiped.getParent());
      Files.writeString(wiped, System.getProperty("apksim.avdWipe"));
    }
    SysFiles.seed();
    dir = data;
    // apksim serve learns the slot from here (not from `stats`, which waits for the activity to start): it empties the
    // slot when the session ends, even if the app never got that far.
    if (System.getProperty("apksim.dataSlots") != null || System.getProperty("apksim.dataSlot") != null) {
      System.err.println("[apksim] data slot " + data + " pid " + ProcessHandle.current().pid());
    }
    Path temp = RuntimeEnvironment.getTempDirectory().getBasePath();
    link(temp.resolve(pkg + "-dataDir"), data);
    // Robolectric's ApplicationInfo.credentialProtectedDataDir, the same folder as dataDir on a device.
    link(temp.resolve("userDataDir"), data);
    // The device protected area (createDeviceProtectedStorageContext): an area of its own, kept as the rest of the
    // app's data is. In the device folder, so --fresh, erase, backups and copies of the slot treat it with the slot.
    Path protectedData = protectedDir(data);
    Files.createDirectories(protectedData);
    link(temp.resolve("deviceDataDir"), protectedData);
  }

  /** What a slot keeps of the app's device protected storage (a device's /data/user_de/0/PACKAGE). */
  static Path protectedDir(Path slot) {
    return SlotDevice.dirFor(slot).resolve("user_de");
  }

  /** Puts a link to `target` where Robolectric made an empty folder of this run's own. */
  private static void link(Path at, Path target) throws Exception {
    Storage.deleteTree(at);
    Files.createSymbolicLink(at, target);
  }
}
