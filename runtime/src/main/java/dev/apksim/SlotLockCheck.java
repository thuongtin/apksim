package dev.apksim;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

/**
 * A data slot stays its instance's until that instance ends, whatever the app does to the `.lock` in its data folder:
 * reading it (as `adb pull` of the folder does, in the app's process) and deleting it (an app that clears its own data)
 * both end the kernel's lock on it. On a plain JVM, in the folder given, by scripts/check-slot-lock.sh; another process
 * looks for a slot each time, as a second launch does.
 */
final class SlotLockCheck {
  private static final String PKG = "com.example";
  private static int failed;

  public static void main(String[] args) throws Exception {
    Path root = Path.of(args[0]);
    if (args.length > 1) {
      System.out.println(args[1].equals("older") ? older(root) : Storage.dataDir(root, PKG).getFileName());
      return;
    }
    Path slot = Storage.dataDir(root, PKG), lock = slot.resolve(".lock"), beside = slot.resolveSibling("default.device");
    check("the first launch gets the slot default", slot.endsWith("default"));
    check("one beside it gets another", next(root).equals("instance-1"));
    check("which is free again once that one ended", next(root).equals("instance-1"));
    check("an apksim that locks only the slot's .lock finds it held", other(root, "older").equals("held"));
    check("so does a tool in this process", SlotLock.held(slot) && SlotLock.tryHold(slot) == null);
    check("and its looking ends no lock", other(root, "older").equals("held"));

    try (InputStream in = Files.newInputStream(lock)) {
      in.readAllBytes();
    }
    check("the slot is still held after its .lock was read", next(root).equals("instance-1"));
    Files.delete(lock);
    check("and after it was deleted", next(root).equals("instance-1"));
    Path theirs = Files.createFile(root.resolve("another's file"));
    Files.deleteIfExists(lock);
    Files.createSymbolicLink(lock, theirs);
    check("and after a link took its name", next(root).equals("instance-1"));
    Storage.clearDataDir(slot);
    if (Files.exists(beside)) Storage.clearDataDir(beside);
    check("and after --fresh emptied the slot", next(root).equals("instance-1"));

    // What copies, moves or deletes a slot: instance-1 is nobody's now.
    Path free = slot.resolveSibling("instance-1");
    try (SlotLock held = SlotLock.tryHold(free)) {
      check("a tool gets a slot nobody has, and no launch does meanwhile", held != null && next(root).equals("instance-2"));
    }
    check("until the tool is done", !SlotLock.held(free) && next(root).equals("instance-1"));
    if (failed > 0) System.exit(1);
  }

  /** What a launch of an apksim from before SlotLock does with the slot default. */
  private static String older(Path root) throws IOException {
    try (FileChannel ch = FileChannel.open(root.resolve("data").resolve(PKG).resolve("default/.lock"), StandardOpenOption.CREATE,
        StandardOpenOption.WRITE)) {
      return ch.tryLock() == null ? "held" : "taken";
    }
  }

  /** The slot another process gets now. */
  private static String next(Path root) throws IOException, InterruptedException {
    return other(root, "next");
  }

  private static String other(Path root, String what) throws IOException, InterruptedException {
    Process p = new ProcessBuilder(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
        System.getProperty("java.class.path"), SlotLockCheck.class.getName(), root.toString(), what))
        .redirectError(ProcessBuilder.Redirect.INHERIT).start();
    String said = new String(p.getInputStream().readAllBytes()).strip();
    p.waitFor();
    return said;
  }

  private static void check(String what, boolean ok) {
    System.out.println((ok ? "ok   " : "FAIL ") + what);
    if (!ok) failed++;
  }
}
