package dev.apksim;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * An app's data goes whole although the app made folders in it read-only: `--fresh` (Storage.clearDataDir), the scratch
 * folder (Storage.deleteTree) and a served session's slot (SlotPack.deleteTree). What a link in it names stays as it was.
 * On a plain JVM, in the folder given, by scripts/check-clear-data.sh.
 */
final class ClearDataCheck {
  private static int failed;

  public static void main(String[] args) throws Exception {
    Path tmp = Path.of(args[0]);
    Path outside = Files.createDirectories(tmp.resolve("outside"));
    Files.writeString(outside.resolve("keep"), "x");
    rights(outside, "r-xr-xr-x");

    Path slot = slot(tmp.resolve("fresh"), outside, true);
    Files.createFile(slot.resolve(".lock"));
    attempt("--fresh", () -> Storage.clearDataDir(slot));
    try (var left = Files.list(slot)) {
      check("--fresh leaves the lock alone", left.map(p -> p.getFileName().toString()).toList().equals(java.util.List.of(".lock")));
    }

    Path scratch = slot(tmp.resolve("scratch"), outside, true);
    Storage.deleteTree(scratch);
    check("the scratch folder goes", gone(scratch));

    // Through folder handles, which a folder nobody may read does not give. One whose names can be listed but not looked
    // at does.
    Path served = slot(tmp.resolve("served"), outside, false);
    for (String to : new String[] {"rw-------", "r--------"}) {
      Path listed = Files.createDirectories(served.resolve(to));
      Files.writeString(listed.resolve("b"), "x");
      rights(listed, to);
    }
    Method m = Class.forName("dev.apksim.serve.SlotPack").getDeclaredMethod("deleteTree", Path.class);
    m.setAccessible(true);
    m.invoke(null, served);
    check("a served session's slot goes", gone(served));

    // One nobody may read stops it, and the error names that folder, not one above it.
    Path stopped = tmp.resolve("stopped"), closed = Files.createDirectories(stopped.resolve("a/b/closed"));
    rights(closed, "---------");
    Method empty = m.getDeclaringClass().getDeclaredMethod("emptyTree", Path.class, java.util.Set.class);
    empty.setAccessible(true);
    try {
      empty.invoke(null, stopped, java.util.Set.of());
      check("a folder nobody may read stops a served session's clearing", false);
    } catch (java.lang.reflect.InvocationTargetException e) {
      check("a folder nobody may read is named: " + e.getCause(),
          e.getCause() instanceof java.nio.file.AccessDeniedException a && "closed".equals(a.getFile()));
    }

    check("what a link names stays", Files.exists(outside.resolve("keep"))
        && PosixFilePermissions.toString(Files.getPosixFilePermissions(outside)).equals("r-xr-xr-x"));
    rights(outside, "rwxr-xr-x");
    if (failed > 0) System.exit(1);
  }

  /** A slot with a read-only folder in a read-only folder, a link out of it, and one the app may not even read. */
  private static Path slot(Path slot, Path outside, boolean unreadable) throws IOException {
    Path libs = Files.createDirectories(slot.resolve("lib-compressed/arm64"));
    Files.writeString(libs.resolve("a.so"), "x");
    Files.createSymbolicLink(libs.resolve("out"), outside);
    rights(libs, "r-x------");
    rights(libs.getParent(), "r-x------");
    if (unreadable) {
      Path closed = Files.createDirectories(slot.resolve("closed"));
      Files.writeString(closed.resolve("b"), "x");
      rights(closed, "---------");
    }
    return slot;
  }

  private static void rights(Path p, String to) throws IOException {
    Files.setPosixFilePermissions(p, PosixFilePermissions.fromString(to));
  }

  private static boolean gone(Path p) {
    return !Files.exists(p, LinkOption.NOFOLLOW_LINKS);
  }

  private interface Step {
    void run() throws IOException;
  }

  private static void attempt(String what, Step step) {
    try {
      step.run();
      check(what, true);
    } catch (IOException | RuntimeException e) {
      check(what + ": " + e, false);
    }
  }

  private static void check(String what, boolean ok) {
    System.out.println((ok ? "ok   " : "FAIL ") + what);
    if (!ok) failed++;
  }
}
