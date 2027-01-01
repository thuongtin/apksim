package dev.apksim;

import android.accounts.Account;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLockInterruptionException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The device's accounts. In a running instance they are the file {@value #FILE} in the slot's device folder
 * ({@link SlotDevice}): out of the app's own data, owner-only, replaced whole (a killed write leaves the old one or the
 * new one) and read again when another of the app's processes has replaced it, under a lock for each change. So it goes
 * with the slot, its backups and copies, and goes when the slot is emptied. Without a slot (test runs) they are in memory.
 * Nothing of its contents is ever logged.
 *
 * <p>A file that is there is never written over unless this process read it: while it cannot be read (no permission, no
 * file descriptor left) every change is refused, and what was read of it before stays. One whose contents are damaged is
 * renamed {@value #CORRUPT} (one copy) before the next one is written.
 */
final class AccountStore {
  static final String PREFIX = "apksim-accounts.";
  static final String FILE = PREFIX + "json";
  static final String LOCK = PREFIX + "lock";
  static final String CORRUPT = PREFIX + "corrupt";

  static final class Entry {
    final Account account;
    String password;
    long lastAuthenticated;
    final Map<String, String> userData = new LinkedHashMap<>();
    final Map<String, String> tokens = new LinkedHashMap<>();
    final Map<String, Integer> visibility = new LinkedHashMap<>();

    Entry(Account account) {
      this.account = account;
    }
  }

  private static final Set<PosixFilePermission> OWNER = PosixFilePermissions.fromString("rw-------");
  private static final Map<Account, Entry> ACCOUNTS = new LinkedHashMap<>();
  private static Path loadedFrom;  // the file ACCOUNTS mirrors, and what it was when read
  private static String stamp;
  private static boolean damaged;  // the file's contents cannot be used: kept aside when the next one is written
  private static Path swept;  // the file beside which leftovers have been removed
  private static boolean interrupted;  // the calling thread's flag, held while files are read and written

  private AccountStore() {}

  static synchronized void clear() {
    ACCOUNTS.clear();
    loadedFrom = null;
    stamp = null;
    damaged = false;
    swept = null;
  }

  static synchronized <T> T read(Function<Map<Account, Entry>, T> reader) {
    Path file = file();
    if (file != null) {
      interrupted = Thread.interrupted();
      try {
        if (!file.equals(swept)) sweepIfIdle(file);
        retried(() -> load(file));
      } catch (IOException e) {
        // only an interrupt gets out of load, and retried takes it
      } finally {
        if (interrupted) Thread.currentThread().interrupt();
      }
    }
    return reader.apply(ACCOUNTS);
  }

  /**
   * Runs [edit] on what is there now and, when it says it changed something, writes that. False without running it when
   * the file is there and cannot be read.
   */
  static synchronized boolean change(Function<Map<Account, Entry>, Boolean> edit) {
    Path file = file();
    if (file == null) return edit.apply(ACCOUNTS);
    interrupted = Thread.interrupted();
    FileChannel lock = null;
    try {
      try {
        lock = retried(() -> lock(file));  // released with the channel
        sweep(file);
      } catch (IOException e) {
        notSaved(e);
      }
      if (!retried(() -> load(file))) return false;
      if (!edit.apply(ACCOUNTS)) return false;
      if (lock != null) {
        try {
          retried(() -> write(file));
        } catch (IOException e) {
          notSaved(e);
        }
      }
      return true;
    } catch (IOException e) {
      return false;  // only an interrupt gets out of load, and retried takes it
    } finally {
      if (lock != null) {
        try {
          lock.close();
        } catch (IOException e) {
          notSaved(e);
        }
      }
      if (interrupted) Thread.currentThread().interrupt();
    }
  }

  /** The change stays in this process' memory. */
  private static void notSaved(IOException e) {
    System.out.println("[apksim] accounts not saved: " + e.getClass().getSimpleName());
  }

  private interface Io<T> {
    T run() throws IOException;
  }

  /** Runs [io] again when an interrupt closed its channel: an app's interrupted thread still has its change written. */
  private static <T> T retried(Io<T> io) throws IOException {
    while (true) {
      try {
        return io.run();
      } catch (ClosedByInterruptException | FileLockInterruptionException e) {
        interrupted |= Thread.interrupted();
      }
    }
  }

  private static FileChannel openLock(Path file) throws IOException {
    return FileChannel.open(file.resolveSibling(LOCK), Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE),
        PosixFilePermissions.asFileAttribute(OWNER));
  }

  private static FileChannel lock(Path file) throws IOException {
    FileChannel channel = openLock(file);
    boolean locked = false;
    try {
      channel.lock();
      locked = true;
      return channel;
    } finally {
      if (!locked) channel.close();
    }
  }

  /** The copies a killed write left, passwords and all. Only under the lock: nobody is writing one then. */
  private static void sweep(Path file) {
    try (DirectoryStream<Path> left = Files.newDirectoryStream(file.getParent(), FILE + ".*.tmp")) {
      for (Path p : left) Files.deleteIfExists(p);
      swept = file;
    } catch (IOException | DirectoryIteratorException e) {
      System.out.println("[apksim] accounts: a leftover copy stays: " + e.getClass().getSimpleName());
    }
  }

  /** {@link #sweep} for a process that only reads, when no other process holds the lock. */
  private static void sweepIfIdle(Path file) {
    try (DirectoryStream<Path> left = Files.newDirectoryStream(file.getParent(), FILE + ".*.tmp")) {
      if (!left.iterator().hasNext()) {
        swept = file;
        return;
      }
    } catch (IOException | DirectoryIteratorException e) {
      return;
    }
    try (FileChannel channel = openLock(file)) {
      if (channel.tryLock() != null) sweep(file);
    } catch (IOException e) {
      // the next read tries again
    }
  }

  private static Path file() {
    Path dir = TestActivities.testRun() ? null : SlotDevice.currentDir();
    return dir == null ? null : dir.resolve(FILE);
  }

  /** What the file is now, "" when there is none, null when that cannot be told. */
  private static String stampOf(Path file) {
    try {
      BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class);
      return a.fileKey() + " " + a.lastModifiedTime() + " " + a.size();
    } catch (NoSuchFileException e) {
      return "";
    } catch (IOException e) {
      return null;
    }
  }

  /**
   * Brings ACCOUNTS up to the file. False when it is there and cannot be read: what was read of it before stays, nothing
   * otherwise, and the next call tries again.
   */
  private static boolean load(Path file) throws IOException {
    String now = stampOf(file);
    if (now != null && file.equals(loadedFrom) && now.equals(stamp)) return true;
    Map<Account, Entry> found = new LinkedHashMap<>();
    boolean broken = false;
    try {
      String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
      ownerOnly(file);  // a copy's
      try {
        parse(text, found);
      } catch (JSONException | IllegalArgumentException e) {
        broken = true;
        // Not the message: a JSONException quotes what it read.
        System.out.println("[apksim] accounts file damaged: " + e.getClass().getSimpleName());
      }
    } catch (NoSuchFileException e) {
      // none yet
    } catch (ClosedByInterruptException e) {
      throw e;
    } catch (IOException e) {
      System.out.println("[apksim] accounts not read, so none is changed: " + e.getClass().getSimpleName());
      if (!file.equals(loadedFrom)) ACCOUNTS.clear();
      return false;
    }
    // a damaged file does not take away what was read of it while it was whole
    if (!broken || !file.equals(loadedFrom)) {
      ACCOUNTS.clear();
      ACCOUNTS.putAll(found);
    }
    damaged = broken;
    loadedFrom = file;
    stamp = now;
    return true;
  }

  private static void ownerOnly(Path file) {
    try {
      if (!Files.getPosixFilePermissions(file).equals(OWNER)) Files.setPosixFilePermissions(file, OWNER);
    } catch (IOException e) {
      System.out.println("[apksim] accounts file not made owner-only: " + e.getClass().getSimpleName());
    }
  }

  private static void parse(String text, Map<Account, Entry> into) throws JSONException {
    JSONArray list = new JSONObject(text).getJSONArray("accounts");
    for (int i = 0; i < list.length(); i++) {
      JSONObject o = list.getJSONObject(i);
      Entry e = new Entry(new Account(o.getString("name"), o.getString("type")));
      e.password = o.has("password") ? o.getString("password") : null;
      e.lastAuthenticated = o.optLong("lastAuthenticated");
      strings(o.optJSONObject("userData"), e.userData);
      strings(o.optJSONObject("tokens"), e.tokens);
      JSONObject visibility = o.optJSONObject("visibility");
      if (visibility != null) {
        for (Iterator<String> k = visibility.keys(); k.hasNext();) {
          String key = k.next();
          if (visibility.opt(key) instanceof Number n) e.visibility.put(key, n.intValue());
        }
      }
      into.put(e.account, e);
    }
  }

  private static void strings(JSONObject from, Map<String, String> into) throws JSONException {
    if (from == null) return;
    for (Iterator<String> k = from.keys(); k.hasNext();) {
      String key = k.next();
      into.put(key, from.getString(key));
    }
  }

  private static Void write(Path file) throws IOException {
    byte[] body;
    try {
      JSONArray list = new JSONArray();
      for (Entry e : ACCOUNTS.values()) {
        list.put(new JSONObject()
            .put("name", e.account.name)
            .put("type", e.account.type)
            .putOpt("password", e.password)
            .put("lastAuthenticated", e.lastAuthenticated)
            .put("userData", new JSONObject(e.userData))
            .put("tokens", new JSONObject(e.tokens))
            .put("visibility", new JSONObject(e.visibility)));
      }
      body = new JSONObject().put("version", 1).put("accounts", list).toString().getBytes(StandardCharsets.UTF_8);
    } catch (JSONException e) {
      throw new IOException("accounts cannot be written as JSON");
    }
    Path tmp = file.resolveSibling(file.getFileName() + Storage.tmpTag());
    FileAttribute<?> owner = PosixFilePermissions.asFileAttribute(OWNER);
    try {
      try (FileChannel out = FileChannel.open(tmp, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), owner)) {
        for (ByteBuffer b = ByteBuffer.wrap(body); b.hasRemaining();) out.write(b);
        out.force(true);
      }
      if (damaged) {
        Files.move(file, file.resolveSibling(CORRUPT), StandardCopyOption.ATOMIC_MOVE);
        damaged = false;
        System.out.println("[apksim] the damaged accounts file is kept as " + CORRUPT);
      }
      Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(tmp);
    }
    stamp = stampOf(file);
    return null;
  }
}
