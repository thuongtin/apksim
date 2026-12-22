package dev.apksim;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The accounts signed in to this instance's app, kept in the data slot's device folder ({@link SlotDevice}), so two
 * slots never share one and `--fresh` forgets them (at once, or at the next launch that may delete them). Only the refresh token is kept, readable by the Mac's user alone; ID
 * tokens stay in memory. A test run has no slot and keeps nothing.
 */
final class GoogleAccounts {
  /** The file's name in the slot's device folder; SlotPack leaves it out of a moved session. */
  static final String FILE = SlotDevice.GOOGLE_ACCOUNTS;

  record Account(String id, String email, String name, String givenName, String familyName, String picture, String refreshToken) {
    /** Not the token: this may end up in a log. */
    @Override
    public String toString() {
      return "Account[" + email + "]";
    }
  }

  private final String client;
  private final Path file;
  private final Map<String, Account> accounts = new LinkedHashMap<>();
  private String signedIn;

  /** {@code folder}: null keeps them in memory. {@code client}: whose tokens these are; another's are not used. */
  GoogleAccounts(Path folder, String client) {
    this.client = client;
    file = folder == null ? null : folder.resolve(FILE);
    if (file == null) return;
    try {
      sweep(folder);
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;
      JSONObject j = new JSONObject(Files.readString(file));
      if (!client.equals(j.optString("client"))) {
        System.err.println("[apksim] google sign-in: this slot's accounts are another OAuth client's; sign in again");
        return;
      }
      JSONArray a = j.getJSONArray("accounts");
      for (int i = 0; i < a.length(); i++) {
        JSONObject o = a.getJSONObject(i);
        accounts.put(o.getString("id"), new Account(o.getString("id"), o.getString("email"), text(o, "name"), text(o, "given_name"),
            text(o, "family_name"), text(o, "picture"), text(o, "refresh_token")));
      }
      signedIn = text(j, "signed_in");
    } catch (IOException | JSONException e) {
      accounts.clear();
      System.err.println("[apksim] google sign-in: cannot read this slot's accounts (" + e.getClass().getSimpleName() + "); sign in again");
    }
  }

  /**
   * Deletes what a launch that ended while it wrote left behind, and after a {@code --fresh} launch without the option
   * the accounts, which that one may not delete ({@link Storage#clearDataDir}). Its mark goes last, so a sweep cut short
   * is done again.
   */
  private static void sweep(Path folder) throws IOException {
    Path mark = folder.resolve(SlotDevice.GOOGLE_ACCOUNTS_CLEARED);
    boolean cleared = Files.exists(mark, LinkOption.NOFOLLOW_LINKS);
    try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, FILE + "*")) {
      for (Path p : files) if (cleared || !p.getFileName().toString().equals(FILE)) Files.delete(p);
    }
    if (cleared) Files.delete(mark);
  }

  private static String text(JSONObject o, String key) {
    return o.isNull(key) ? null : o.optString(key);
  }

  synchronized List<Account> list() {
    return new ArrayList<>(accounts.values());
  }

  synchronized Account get(String id) {
    return accounts.get(id);
  }

  synchronized Account byEmail(String email) {
    for (Account a : accounts.values()) if (a.email().equalsIgnoreCase(email)) return a;
    return null;
  }

  /** The account the app is signed in with, or null. */
  synchronized Account signedIn() {
    return signedIn == null ? null : accounts.get(signedIn);
  }

  /** {@code id}: null signs out; the account stays in the list. */
  synchronized void setSignedIn(String id) {
    if (java.util.Objects.equals(id, signedIn)) return;
    signedIn = id;
    save();
  }

  /** Adds an account or brings one up to date; a sign-in that gave no refresh token keeps the one there was. */
  synchronized Account put(Account a) {
    Account old = accounts.get(a.id());
    if (a.refreshToken() == null && old != null) {
      a = new Account(a.id(), a.email(), a.name(), a.givenName(), a.familyName(), a.picture(), old.refreshToken());
    }
    accounts.put(a.id(), a);
    save();
    return a;
  }

  /** Brings an account up to date unless it was removed meanwhile. */
  synchronized boolean update(Account a) {
    if (!accounts.containsKey(a.id())) return false;
    if (!accounts.get(a.id()).equals(a)) put(a);
    return true;
  }

  synchronized void remove(String id) {
    if (accounts.remove(id) == null) return;
    if (id.equals(signedIn)) signedIn = null;
    save();
  }

  private void save() {
    if (file == null) return;
    Path temp = null;
    try {
      JSONArray list = new JSONArray();
      for (Account a : accounts.values()) {
        list.put(new JSONObject().put("id", a.id()).put("email", a.email()).putOpt("name", a.name()).putOpt("given_name", a.givenName())
            .putOpt("family_name", a.familyName()).putOpt("picture", a.picture()).putOpt("refresh_token", a.refreshToken()));
      }
      String text = new JSONObject().put("client", client).putOpt("signed_in", signedIn).put("accounts", list).toString();
      // Made with its permissions, so never readable by others, not even while it is written.
      temp = Files.createTempFile(file.getParent(), FILE, ".tmp",
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
      Files.writeString(temp, text);
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException | JSONException e) {
      System.err.println("[apksim] google sign-in: cannot keep this slot's accounts: " + e.getClass().getSimpleName());
      if (temp != null) {
        try {
          Files.deleteIfExists(temp);
        } catch (IOException ignored) {
          // nothing more to do: it is the user's own folder
        }
      }
    }
  }
}
