package dev.apksim;

import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.Map;

/** A separate writer for check-slot-writes.py: the same lock and settings writer as a launch. */
final class SlotWriteCheck {
  public static void main(String[] args) throws Exception {
    Path slot = Path.of(args[0]);
    try (SlotLock held = SlotLock.take(slot)) {
      if (held == null) System.exit(12);
      if (args[1].equals("permissions")) {
        // A directory cannot be replaced by a file. Remove it after the failed write, as when space returns.
        Path dir = SlotDevice.dirFor(slot), target = dir.resolve(PermissionStore.FILE);
        var field = SlotDevice.class.getDeclaredField("dir");
        field.setAccessible(true);
        field.set(null, dir);
        var states = PermissionStore.class.getDeclaredField("states");
        states.setAccessible(true);
        states.set(null, new java.util.TreeMap<>(Map.of("example", PermissionStore.GRANTED)));
        var save = PermissionStore.class.getDeclaredMethod("save");
        save.setAccessible(true);
        java.nio.file.Files.createDirectory(target);
        save.invoke(null);
        java.nio.file.Files.delete(target);
        SlotDevice.flush();
        if (!java.nio.file.Files.readString(target).contains("example=granted")) throw new AssertionError();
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
