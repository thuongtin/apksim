package dev.apksim;

import android.accounts.Account;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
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
 */
final class AccountStore {
  static final String PREFIX = "apksim-accounts.";
  static final String FILE = PREFIX + "json";
  static final String LOCK = PREFIX + "lock";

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

  private AccountStore() {}

  static synchronized void clear() {
    ACCOUNTS.clear();
    loadedFrom = null;
    stamp = null;
  }

  static synchronized <T> T read(Function<Map<Account, Entry>, T> reader) {
    load(file());
    return reader.apply(ACCOUNTS);
  }

  /** Runs [edit] on what is there now and, when it says it changed something, writes that. */
  static synchronized boolean change(Function<Map<Account, Entry>, Boolean> edit) {
    Path file = file();
    if (file == null) {
      load(null);
      return edit.apply(ACCOUNTS);
    }
    Boolean changed = null;  // what the edit said, once it has run
    try (FileChannel lock = FileChannel.open(file.resolveSibling(LOCK), Set.of(StandardOpenOption.CREATE,
        StandardOpenOption.WRITE), PosixFilePermissions.asFileAttribute(OWNER))) {
      lock.lock();  // released with the channel
      load(file);
      changed = edit.apply(ACCOUNTS);
      if (changed) write(file);
      return changed;
    } catch (IOException e) {
      // The change stays in this process' memory.
      System.out.println("[apksim] accounts not saved: " + e.getClass().getSimpleName());
      if (changed != null) return changed;  // made already: running it again would find it done and say no
      load(file);
      return edit.apply(ACCOUNTS);
    }
  }

  private static Path file() {
    Path dir = TestActivities.testRun() ? null : SlotDevice.currentDir();
    return dir == null ? null : dir.resolve(FILE);
  }

  private static String stampOf(Path file) {
    try {
      BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class);
      return a.fileKey() + " " + a.lastModifiedTime() + " " + a.size();
    } catch (IOException e) {
      return "";
    }
  }

  /** After SlotDevice.close (`file` null) what was read stays: the app may still ask while it ends. */
  private static void load(Path file) {
    if (file == null) return;
    String now = stampOf(file);
    if (file.equals(loadedFrom) && now.equals(stamp)) return;
    ACCOUNTS.clear();
    loadedFrom = file;
    stamp = now;
    try {
      String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
      if (!Files.getPosixFilePermissions(file).equals(OWNER)) Files.setPosixFilePermissions(file, OWNER);  // a copy's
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
            e.visibility.put(key, visibility.getInt(key));
          }
        }
        ACCOUNTS.put(e.account, e);
      }
    } catch (NoSuchFileException e) {
      // none yet
    } catch (IOException | JSONException | IllegalArgumentException e) {
      ACCOUNTS.clear();
      // Not the message: a JSONException quotes what it read.
      System.out.println("[apksim] accounts not read, starting with none: " + e.getClass().getSimpleName());
    }
  }

  private static void strings(JSONObject from, Map<String, String> into) throws JSONException {
    if (from == null) return;
    for (Iterator<String> k = from.keys(); k.hasNext();) {
      String key = k.next();
      into.put(key, from.getString(key));
    }
  }

  private static void write(Path file) throws IOException {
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
      Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(tmp);
    }
    stamp = stampOf(file);
  }
}
