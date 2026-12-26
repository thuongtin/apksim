package dev.apksim;

import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** A separate writer for check-slot-writes.py: the same lock and settings writer as a launch. */
final class SlotWriteCheck {
  private static Path device(Path slot) throws Exception {
    Path dir = SlotDevice.dirFor(slot);
    var field = SlotDevice.class.getDeclaredField("dir");
    field.setAccessible(true);
    field.set(null, dir);
    return dir;
  }

  public static void main(String[] args) throws Exception {
    Path slot = Path.of(args[0]);
    if (args[1].startsWith("child")) {
      // Load a child's launch description, without starting a binder or a second app.
      Path launch = slot.resolve("child.properties");
      Files.writeString(launch, "clock=0\nuid=1\nhandle=1\npermissions=\ndata=" + slot + "\nslot=probe\n");
      System.setProperty("apksim.process", launch.toString());
      if (!AppProcesses.launch() || !AppProcesses.other()) throw new AssertionError();
      Path dir = device(slot), target = dir.resolve(PermissionStore.FILE);
      Files.writeString(target, "old=granted\nexample=denied\n");
      if (!PermissionStore.DENIED.equals(PermissionStore.state("example"))) throw new AssertionError();
      // The child's stale map must not overwrite a newer parent grant when filtering the manifest.
      boolean blocked = args[1].equals("child-blocked");
      if (blocked) {
        Files.delete(target);
        Files.createDirectory(target);
      } else Files.writeString(target, "example=granted\n");
      PermissionStore.load(List.of("example"));
      if (blocked) {
        Files.delete(target);
        Files.writeString(target, "example=granted\n");
      }
      SlotDevice.flush();
      if (!PermissionStore.result().equals("ok")) throw new AssertionError(PermissionStore.result());
      if (!Files.readString(target).equals("example=granted\n")) throw new AssertionError("lost parent grant");
      return;
    }
    try (SlotLock held = SlotLock.take(slot)) {
      if (held == null) System.exit(12);
      if (args[1].equals("lock")) return;
      if (args[1].equals("permissions")) {
        // A directory cannot be replaced by a file. Remove it after the failed write, as when space returns.
        Path target = device(slot).resolve(PermissionStore.FILE);
        var states = PermissionStore.class.getDeclaredField("states");
        states.setAccessible(true);
        states.set(null, new java.util.TreeMap<>(Map.of("example", PermissionStore.GRANTED)));
        var save = PermissionStore.class.getDeclaredMethod("save");
        save.setAccessible(true);
        Files.createDirectory(target);
        save.invoke(null);
        String result = PermissionStore.result();
        if (!Answers.isFailed(result) || !result.contains("not saved")) throw new AssertionError(result);
        Files.delete(target);
        SlotDevice.flush();
        if (!PermissionStore.result().equals("ok")) throw new AssertionError("still pending");
        if (!Files.readString(target).contains("example=granted")) throw new AssertionError();
        return;
      }
      var write = SlotDevice.class.getDeclaredMethod("write", Path.class, Map.class, String.class);
      write.setAccessible(true);
      try {
        write.invoke(null, SlotDevice.dirFor(slot).resolve("settings.properties"),
            Map.of("key", "a".repeat(Integer.parseInt(args[1]))), "test");
      } catch (InvocationTargetException e) {
        if (!(e.getCause() instanceof java.io.IOException)) throw e;
        System.err.println(e.getCause());
        System.exit(1);
      }
    }
  }
}
