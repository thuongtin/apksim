package dev.apksim;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * What the device remembers of the app's runtime permissions, as a phone does across the app's process: granted, denied
 * once (the app is told to show a rationale) or denied twice (not asked again, Android 11's "don't ask again"). Kept in
 * the data slot's device folder ({@link SlotDevice}), so it goes with the slot: {@code --fresh}, {@code ctl.py erase},
 * an instance's delete and a slot's copy or move take it along. Only what a person or a command decided is kept, not
 * what a launch option gave ({@code --permissions}, {@code apksim.maestroPermissions}, {@code adb install -g}). A test
 * run has no slot and keeps nothing.
 */
final class PermissionStore {
  static final String FILE = "apksim-permissions.properties";
  static final String GRANTED = "granted";
  static final String DENIED = "denied";
  static final String FIXED = "fixed";
  /** Far more than any manifest's permissions take: a larger file is not one this wrote. */
  private static final long MAX_BYTES = 256 * 1024;

  private static Map<String, String> states;

  private PermissionStore() {}

  private static Path file() {
    Path dir = SlotDevice.currentDir();
    return dir == null ? null : dir.resolve(FILE);
  }

  private static Map<String, String> states() {
    if (states != null) return states;
    Map<String, String> read = new TreeMap<>();
    Path f = file();
    if (f == null) return read;  // not kept: the slot may still come
    try {
      if (Files.isRegularFile(f) && Files.size(f) <= MAX_BYTES) {
        Properties p = new Properties();
        try (Reader in = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
          p.load(in);
        }
        for (String name : p.stringPropertyNames()) {
          String s = p.getProperty(name);
          if (s.equals(GRANTED) || s.equals(DENIED) || s.equals(FIXED)) read.put(name, s);
        }
      }
    } catch (IOException | IllegalArgumentException e) {  // damaged: as if nothing was granted
      System.err.println("[apksim] permissions: " + f + " cannot be read, starting with none granted: " + e);
      read.clear();
    }
    states = read;
    return states;
  }

  /**
   * At the app's start: forgets what its manifest no longer asks for (an update that dropped a permission), and returns
   * what is remembered of the rest.
   */
  static synchronized Map<String, String> load(List<String> runtime) {
    if (TestActivities.testRun()) return Map.of();
    Map<String, String> all = states();
    if (all.keySet().retainAll(runtime)) save();
    return new TreeMap<>(all);
  }

  static synchronized String state(String permission) {
    return TestActivities.testRun() ? null : states().get(permission);
  }

  /** Those denied, once or for good, in name order. */
  static synchronized List<String> denied() {
    List<String> out = new ArrayList<>();
    if (TestActivities.testRun()) return out;
    states().forEach((p, s) -> {
      if (!s.equals(GRANTED)) out.add(p);
    });
    return out;
  }

  /** Of those, the ones not asked again. */
  static synchronized List<String> deniedForGood() {
    List<String> out = denied();
    out.removeIf(p -> !FIXED.equals(state(p)));
    return out;
  }

  /** A person allowed it, or `pm grant`. */
  static synchronized void granted(String permission) {
    put(permission, GRANTED);
  }

  /** A person chose "Don't allow": the second time is for good. */
  static synchronized void deniedByUser(String permission) {
    put(permission, state(permission) == null || GRANTED.equals(state(permission)) ? DENIED : FIXED);
  }

  /** `pm revoke`: the grant goes, a remembered denial stays. */
  static synchronized void revoked(String permission) {
    if (GRANTED.equals(state(permission))) put(permission, null);
  }

  /** `permission reset`. */
  static synchronized void clear() {
    if (TestActivities.testRun() || states().isEmpty()) return;
    states().clear();
    save();
  }

  /** Keeps [state] (null: nothing) for a runtime permission the app asks for; others last as long as the process. */
  private static void put(String permission, String state) {
    if (TestActivities.testRun()) return;
    android.app.Application app = org.robolectric.RuntimeEnvironment.application;  // null in the Application's constructor
    if (app == null || state != null && !InstallState.runtimeRequested(app, app.getPackageName()).contains(permission)) return;
    Map<String, String> all = states();
    String was = state == null ? all.remove(permission) : all.put(permission, state);
    if (!java.util.Objects.equals(was, state)) save();
  }

  private static void save() {
    Path f = file();
    if (f == null) return;
    Path tmp = f.resolveSibling(FILE + Storage.tmpTag());
    try {
      Properties p = new Properties();
      p.putAll(states);
      try (Writer out = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
        p.store(out, null);
      }
      Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      System.err.println("[apksim] permissions: could not save: " + e);
      try {
        Files.deleteIfExists(tmp);
      } catch (IOException ignored) {
        // The slot's next clearing takes it.
      }
    }
  }
}
