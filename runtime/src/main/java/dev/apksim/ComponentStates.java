package dev.apksim;

import android.content.ComponentName;
import android.content.pm.PackageManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * The enabled states an app gave its own components ({@code PackageManager.setComponentEnabledSetting}) outlive its
 * process: a device's package manager keeps them with the install until the app is removed, so they are in
 * {@code <slot>.device/component-states} here and closing the app and opening it on the same data finds them again.
 * Robolectric keeps them in a map of the process, so every launch began with the manifest's. An app that disables a
 * component to mark its install, and takes "my data says disabled, the system says default" for data restored on
 * another phone, found that at every start and threw its device registration away each time.
 *
 * <p>One line a component that differs from the manifest: the class and the state. It is written whole, synced and
 * renamed into place, on the calling thread as the change is made (a device's call returns after the package manager
 * has it), so a process killed afterwards still has it. Test runs have no slot and keep nothing.
 */
public final class ComponentStates {
  private ComponentStates() {}

  static final String FILE = "component-states";
  private static final String COMMENT = "apksim component enabled states";

  private static Path file;  // null: nothing is kept
  private static final Map<String, String> kept = new TreeMap<>();
  private static boolean loading;
  private static boolean unsaved;  // a write failed: the file is behind what is kept

  /** Once the package manager has the app and before any of its code runs: what an earlier run left. */
  static synchronized void load() {
    file = null;
    kept.clear();
    unsaved = false;
    Path dir = SlotDevice.currentDir();
    String pkg = System.getProperty("apksim.package");
    if (dir == null || pkg == null) return;
    Path from = dir.resolve(FILE);
    Properties saved = new Properties();
    try (var in = Files.newBufferedReader(from)) {
      saved.load(in);
    } catch (java.nio.file.NoSuchFileException e) {
      // None saved.
    } catch (java.nio.charset.CharacterCodingException | IllegalArgumentException e) {
      System.err.println("[apksim] component states ignored: " + from + ": " + e);
    } catch (IOException | RuntimeException e) {
      System.err.println("[apksim] component states unreadable, not saving this session: " + from + ": " + e);
      return;
    }
    PackageManager pm = org.robolectric.RuntimeEnvironment.systemContext.getPackageManager();
    loading = true;
    try {
      for (String name : saved.stringPropertyNames()) {
        int state;
        try {
          state = Integer.parseInt(saved.getProperty(name).trim());
        } catch (NumberFormatException e) {
          continue;
        }
        if (state != PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            && state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
          continue;
        }
        try {
          pm.setComponentEnabledSetting(new ComponentName(pkg, name), state, PackageManager.DONT_KILL_APP);
          kept.put(name, String.valueOf(state));
        } catch (RuntimeException e) {
          // A class this version's manifest lacks: the package manager drops its state with it.
        }
      }
    } finally {
      loading = false;
    }
    // Another process of the app reads what the default one keeps and saves nothing of its own.
    if (AppProcesses.other()) return;
    file = from;
    // A line passed over is gone from the file too, as a device forgets the state of a component an update removed:
    // or the version that has the class again would find it.
    if (kept.size() != saved.size()) save();
  }

  private static void save() {
    try {
      if (kept.isEmpty()) Files.deleteIfExists(file);
      else SlotDevice.write(file, kept, COMMENT);
      unsaved = false;
    } catch (IOException | RuntimeException e) {
      unsaved = true;  // the next change writes it, also one to the state it has
      System.err.println("[apksim] could not save component states: " + e);
    }
  }

  private static final ThreadLocal<Boolean> QUIET = new ThreadLocal<>();

  /**
   * A change the runtime makes for itself (Robolectric's ActivityController enables each activity it starts): it is
   * not saved, so what the app last chose for the component is what the next launch begins with.
   */
  public static void notTheApps(Runnable change) {
    Boolean before = QUIET.get();
    QUIET.set(Boolean.TRUE);
    try {
      change.run();
    } finally {
      if (before == null) QUIET.remove();
    }
  }

  /** The app set a component of its own: after the package manager took it, on the caller's thread. */
  public static synchronized void changed(ComponentName component, int state) {
    if (loading || QUIET.get() != null || file == null || !component.getPackageName().equals(System.getProperty("apksim.package"))) return;
    String now = state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ? null : String.valueOf(state);
    String before = now == null ? kept.remove(component.getClassName()) : kept.put(component.getClassName(), now);
    if (java.util.Objects.equals(before, now) && !unsaved) return;
    save();
  }

  /** The slot is given up: what becomes of the package manager after this is not the slot's. */
  static synchronized void close() {
    file = null;
    kept.clear();
  }
}
