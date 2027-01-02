package dev.apksim;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A data slot's lock: an instance's for as long as it runs, or a tool's while it copies, moves or deletes the slot. The
 * kernel ends it with the process. Two files are locked, the {@code .lock} in the slot and one in the {@code .device}
 * folder beside it. The first is in the app's own data folder, and the app's file calls are this process's: a POSIX lock
 * ends when its process closes any descriptor of the file, so `adb pull` of the folder ended it, and an app that deletes
 * all it has deletes the file too. The next launch then ran on the same data, and `--fresh` or an erase emptied it under
 * the app. The second is where the app sees no file. Both are taken, so an apksim that knows only the first (another
 * checkout, an older release) is kept out as before.
 */
public final class SlotLock implements AutoCloseable {
  private static final String NAME = ".lock";
  /**
   * The slots locked here: a second channel on a lock file, closed, would end the first's lock. {@link #held} and
   * {@link #lock} exclude each other for the same reason: a look that began before the lock was taken would end it.
   */
  private static final Set<Path> OURS = ConcurrentHashMap.newKeySet();

  private final Path slot;
  private final List<FileChannel> open = new ArrayList<>(2);

  private SlotLock(Path slot) {
    this.slot = slot;
  }

  /** An instance's: the slot is made if need be. Null while another has it. */
  static SlotLock take(Path slot) throws IOException {
    Files.createDirectories(slot);
    SlotLock held = lock(slot, true);
    if (held != null) sweep(beside(slot));
    return held;
  }

  /** Only the holder of both locks may remove an interrupted writer's files. Never walk app data. */
  private static void sweep(Path device) {
    if (Files.isSymbolicLink(device)) return;
    try (var files = Files.newDirectoryStream(device)) {
      for (Path f : files) {
        String name = f.getFileName().toString();
        if (name.endsWith(".tmp") && name.matches(
            "(settings\\.properties|app-locales\\.properties|install-time|apksim-permissions\\.properties|health\\.store"
            + "|android-id\\.properties|boot\\.properties|component-states)\\.[0-9]+-[0-9a-f]{1,16}\\.tmp") && Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) {
          Files.deleteIfExists(f);
        }
      }
    } catch (IOException | java.nio.file.DirectoryIteratorException e) {
      System.err.println("[apksim] could not clean up slot files: " + e);
    }
  }

  /** A tool's, of a slot there is. Null while an instance or another tool has it. */
  public static SlotLock tryHold(Path slot) throws IOException {
    return lock(slot, false);
  }

  /** Whether an instance or a tool has the slot now, or it cannot be told. */
  public static synchronized boolean held(Path slot) {
    if (OURS.contains(key(slot))) return true;
    for (Path f : List.of(slot.resolve(NAME), beside(slot).resolve(NAME))) {
      if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) continue;
      try (FileChannel ch = FileChannel.open(f, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
        if (ch.tryLock() == null) return true;
      } catch (IOException | OverlappingFileLockException e) {
        return true;
      }
    }
    return false;
  }

  private static synchronized SlotLock lock(Path slot, boolean instance) throws IOException {
    SlotLock l = new SlotLock(key(slot));
    if (!OURS.add(l.slot)) return null;
    boolean got = false;
    try {
      // The slot's own first, the folder beside it after: who deletes both holds the first until the last is gone.
      if (!l.add(slot.resolve(NAME))) return null;
      Path device = beside(slot);
      if (instance) Files.createDirectories(device);
      got = !instance && !Files.isDirectory(device, LinkOption.NOFOLLOW_LINKS) || l.add(device.resolve(NAME));
      return got ? l : null;
    } finally {
      if (!got) l.close();
    }
  }

  private boolean add(Path file) throws IOException {
    // A link or a folder of this name is the app's making. It is not followed, and nobody's lock is on it.
    if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return true;
    FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    open.add(ch);
    try {
      return ch.tryLock() != null;
    } catch (OverlappingFileLockException e) {
      return false;
    }
  }

  private static Path key(Path slot) {
    return slot.toAbsolutePath().normalize();
  }

  private static Path beside(Path slot) {
    return slot.resolveSibling(slot.getFileName() + ".device");
  }

  /** Lets go of the slot. */
  @Override
  public void close() {
    for (FileChannel ch : open) {
      try {
        ch.close();
      } catch (IOException e) {
        // ends with the process
      }
    }
    OURS.remove(slot);
  }
}
