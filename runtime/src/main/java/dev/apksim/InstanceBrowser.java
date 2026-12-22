package dev.apksim;

import android.net.Uri;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The instance's own browser (docs/internals/browser.md): a real browser window whose cookies and storage are this
 * instance's alone, for what an Android phone shows in Chrome (a link that leaves the app, a Custom Tab, a sign-in page).
 *
 * <p>{@link #open} shows a page and waits for it to come back to the app: a redirect to one of the caller's addresses, or
 * the user closing it. The page is not the app's to read or drive, as on a phone: the native helper (native/browser.m)
 * hands over the redirect's address and nothing else. Neither address is logged here; they carry sign-in codes.
 *
 * <p>The browser starts at the first {@code open} and ends a few seconds after its last page.
 */
public final class InstanceBrowser {
  private InstanceBrowser() {}

  public enum Status {
    /** The page went to one of the addresses waited for: {@link Result#redirect}. Its window is closed. */
    REDIRECT,
    /** The user closed the page, {@link Request#cancel} was called, or the browser ended. */
    CANCELLED,
    /** No page was shown: {@link Result#reason} says why, for the user. */
    UNAVAILABLE
  }

  /** How it ended. Do not log {@code redirect}: it has the sign-in's code. */
  public record Result(Status status, Uri redirect, String reason) {
    @Override public String toString() {
      return status + (redirect == null ? "" : " " + redirect.getScheme() + ":...") + (reason == null ? "" : " (" + reason + ")");
    }
  }

  /** Called once, on the main thread, never from inside {@link #open}. */
  public interface Callback {
    void done(Result result);
  }

  public interface Request {
    /** Closes the page; {@link Status#CANCELLED} follows unless it had already ended. Any thread. */
    void cancel();
  }

  /**
   * Shows URL (http or https) and waits for a redirect to one of REDIRECTS: whole addresses, a custom scheme's
   * ({@code com.example.app:/cb}), an https one's or a loopback one's ({@code http://127.0.0.1:8080/cb}). One matches with
   * the same scheme, host, port and path, whatever its query and fragment; an address with no path takes any. Checking
   * {@code state}, PKCE and the like stays the caller's. Any thread.
   */
  public static Request open(String url, List<String> redirects, Callback callback) {
    List<String> schemes = new ArrayList<>();
    List<String> hosts = new ArrayList<>();
    List<Uri> wanted = new ArrayList<>();
    for (String r : redirects) {
      Uri u = Uri.parse(r);
      if (u.getScheme() == null) throw new IllegalArgumentException("not an absolute address: " + r);
      wanted.add(u);
      if (web(u)) hosts.add(u.getPort() < 0 ? lower(u.getHost()) : lower(u.getHost()) + ":" + u.getPort());
      else schemes.add(lower(u.getScheme()));
    }
    return open(url, schemes, hosts, (from, u) -> wanted.stream().anyMatch(w -> same(w, u)), callback);
  }

  private static boolean same(Uri wanted, Uri u) {
    if (!wanted.getScheme().equalsIgnoreCase(u.getScheme()) || port(wanted) != port(u)) return false;
    if (!lower(wanted.getHost()).equals(lower(u.getHost()))) return false;
    String path = path(wanted);
    return path.isEmpty() || path.equals(path(u));
  }

  /** The path, also of an address with no slash after its scheme ({@code com.example.app:cb?code=1}). */
  private static String path(Uri u) {
    if (u.isHierarchical()) return u.getPath() == null ? "" : u.getPath();
    String s = u.getEncodedSchemeSpecificPart();
    int q = s.indexOf('?');
    return Uri.decode(q < 0 ? s : s.substring(0, q));
  }

  private static int port(Uri u) {
    if (u.getPort() >= 0) return u.getPort();
    return "https".equalsIgnoreCase(u.getScheme()) ? 443 : "http".equalsIgnoreCase(u.getScheme()) ? 80 : -1;
  }

  static boolean web(Uri u) {
    return "http".equalsIgnoreCase(u.getScheme()) || "https".equalsIgnoreCase(u.getScheme());
  }

  private static String lower(String s) {
    return s == null ? "" : s.toLowerCase(Locale.ROOT);
  }

  // ---------------------------------------------------------------- the helper

  private static final class Page implements Request {
    final long id;
    final String url;
    final List<String> schemes;
    final List<String> hosts;
    final BiPredicate<Uri, Uri> takes;
    final Callback callback;
    /** The helper has it: when it goes, so did the page. Before that (it was just ending) another helper gets it. */
    boolean shown;

    Page(long id, String url, List<String> schemes, List<String> hosts, BiPredicate<Uri, Uri> takes, Callback callback) {
      this.id = id;
      this.url = url;
      this.schemes = schemes;
      this.hosts = hosts;
      this.takes = takes;
      this.callback = callback;
    }

    @Override public void cancel() {
      synchronized (LOCK) {
        if (pages.containsKey(id) && toHelper != null) send("close", id);
      }
    }
  }

  private static final Object LOCK = new Object();
  /** Open pages by id, oldest first. */
  private static final Map<Long, Page> pages = new LinkedHashMap<>();
  private static long lastId;
  private static Process helper;
  private static OutputStream toHelper;

  /**
   * As the public one, for addresses only TAKES knows (the app's intent filters). SCHEMES (custom ones) and HOSTS
   * ({@code host}, {@code host:port}, {@code *.host}, for http and https) say which navigations it is asked about, on
   * the main thread: the page it leaves, when that is on the same host (else null), and the address. The page waits
   * meanwhile, and goes on to an address it refuses.
   */
  static Request open(String url, List<String> schemes, List<String> hosts, BiPredicate<Uri, Uri> takes, Callback callback) {
    synchronized (LOCK) {
      Page p = new Page(++lastId, url, schemes, hosts, takes, callback);
      pages.put(p.id, p);
      if (toHelper != null) show(p);
      else start();
      return p;
    }
  }

  /** Brings the browser's window to the front; false when no page is open. */
  static boolean front() {
    synchronized (LOCK) {
      Page last = last();
      if (last == null || toHelper == null) return false;
      send("front", last.id);
      return true;
    }
  }

  private static Page last() {
    Page last = null;
    for (Page p : pages.values()) last = p;
    return last;
  }

  /** Closes the page opened last. */
  static void closeLast() {
    synchronized (LOCK) {
      Page last = last();
      if (last != null && toHelper != null) send("close", last.id);
    }
  }

  /** Why this instance has no browser of its own, for the user, or null when it has one. Takes ~10 ms. Any thread. */
  public static String unavailableReason() {
    return unavailableReason("window", "an instance's own browser");
  }

  /** The same for either of the helper's engines ({@link WebViews}): KIND is {@code window} or {@code webview}. */
  static String unavailableReason(String kind, String what) {
    if (!HostOs.MAC) return what + " needs a Mac";
    if (!Files.isExecutable(program())) return "this apksim has no " + program().getFileName();
    if (Host.dataDir() == null || SlotDevice.currentDir() == null) return "no data slot (a test run)";
    try {
      Process p = new ProcessBuilder(program().toString(), "status", kind).redirectError(ProcessBuilder.Redirect.DISCARD).start();
      p.getOutputStream().close();
      String said = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
      return switch (said) {
        case "installed" -> null;
        case "missing" -> "its engine is not installed: run `apksim browser install`";
        default -> said.isEmpty() ? "its helper did not run" : said;
      };
    } catch (IOException e) {
      return "cannot run " + program().getFileName() + ": " + e.getMessage();
    }
  }

  private static Path program() {
    return Path.of(System.getProperty("apksim.runtime"), "apksim-browser");
  }

  /**
   * The proxy this instance's browser goes through ({@code http://HOST:PORT}, {@code https://} or {@code socks5://}), or
   * null. With one, every connection goes through it, names are resolved by it, and nothing goes out when it is down
   * (browser.md "Proxy").
   */
  static String proxy() {
    String p = System.getProperty("apksim.browser.proxy");
    return p == null || p.isEmpty() ? null : p;
  }

  /** The helper's command line for this slot's engine of KIND, with the proxy. */
  static List<String> command(String kind) throws IOException {
    Path slot = Host.dataDir();
    Path device = SlotDevice.currentDir();
    if (!HostOs.MAC || !Files.isExecutable(program()) || slot == null || device == null) {
      throw new IOException(unavailableReason(kind, "an instance's own browser"));
    }
    List<String> cmd = new ArrayList<>(List.of(program().toString(), kind,
        Path.of(System.getProperty("apksim.cacheRoot")).toAbsolutePath().getParent().toString(),
        System.getProperty("apksim.package"), slot.getFileName().toString(), profileId(device)));
    if (proxy() != null) cmd.addAll(List.of("--proxy", proxy()));
    return cmd;
  }

  private static void start() {
    String why = null;
    try {
      if (!HostOs.MAC || !Files.isExecutable(program()) || Host.dataDir() == null || SlotDevice.currentDir() == null) {
        why = unavailableReason();
      } else {
        List<String> cmd = command("window");
        if (SimWindow.isHeadless()) cmd.add("--headless");
        else if (!"canvas".equals(System.getProperty("apksim.window", "canvas"))) cmd.add("--background");
        Process p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        helper = p;
        toHelper = p.getOutputStream();
        pages.values().forEach(InstanceBrowser::show);
        Thread t = new Thread(() -> read(p), "apksim-browser");
        t.setDaemon(true);
        t.start();
      }
    } catch (IOException e) {
      why = "cannot start " + program().getFileName() + ": " + e.getMessage();
    }
    if (why != null) failAll(why);
  }

  /** The slot's browser profile's name, kept with the slot: a slot that was emptied has a new, empty profile. */
  private static synchronized String profileId(Path device) throws IOException {
    Path f = device.resolve("browser-profile");
    if (Files.exists(f)) {
      String id = Files.readString(f).trim();
      if (id.matches("[0-9a-f]{32}")) return id;
    }
    String id = java.util.UUID.randomUUID().toString().replace("-", "");
    Files.writeString(f, id);
    return id;
  }

  private static void show(Page p) {
    try {
      write(new JSONObject().put("cmd", "open").put("id", p.id).put("url", p.url)
          .put("schemes", new JSONArray(p.schemes)).put("hosts", new JSONArray(p.hosts)));
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void send(String cmd, long id) {
    try {
      write(new JSONObject().put("cmd", cmd).put("id", id));
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void write(JSONObject o) {
    try {
      toHelper.write((o + "\n").getBytes(StandardCharsets.UTF_8));
      toHelper.flush();
    } catch (IOException e) {
      // It has gone: read() sees the end and starts another for the pages it never had.
    }
  }

  private static void read(Process p) {
    String failed = null;
    try (BufferedReader in = p.inputReader(StandardCharsets.UTF_8)) {
      for (String line; (line = in.readLine()) != null; ) {
        JSONObject o = new JSONObject(line);
        long id = o.optLong("id");
        switch (o.optString("ev")) {
          case "opened" -> {
            synchronized (LOCK) {
              Page page = pages.get(id);
              if (page != null) page.shown = true;
            }
          }
          case "candidate" -> {
            Uri to = Uri.parse(o.getString("url"));
            Uri from = o.has("from") ? Uri.parse(o.getString("from")) : null;
            main(() -> decide(id, from, to));
          }
          case "closed" -> end(id, new Result(o.has("why") ? Status.UNAVAILABLE : Status.CANCELLED, null, o.optString("why", null)));
          case "failed" -> failed = o.optString("why");
          default -> { }
        }
      }
    } catch (IOException | JSONException e) {
      failed = "its helper's answer could not be read";  // (not the line: it may be a redirect)
      p.destroy();
    }
    synchronized (LOCK) {
      if (helper == p) {
        helper = null;
        toHelper = null;
      }
      if (failed != null) {
        failAll(failed);
        return;
      }
      for (Page page : List.copyOf(pages.values())) if (page.shown) end(page.id, new Result(Status.CANCELLED, null, "the browser ended"));
      // A page asked for as the idle browser was ending. (One that ends without a word each time would go round for ever:
      // it says "failed" instead, and a crash leaves an exit status.)
      if (!pages.isEmpty() && toHelper == null) {
        int status = -1;
        try {
          status = p.waitFor();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        if (status == 0) start();
        else failAll("its helper ended with status " + status);
      }
    }
  }

  /** On the main thread: is this address the app's? */
  private static void decide(long id, Uri from, Uri to) {
    Page p;
    synchronized (LOCK) {
      p = pages.get(id);
    }
    if (p == null) return;
    boolean take = p.takes.test(from, to);
    synchronized (LOCK) {
      if (!pages.containsKey(id)) return;
      if (toHelper != null) send(take ? "take" : "pass", id);
    }
    if (take) end(id, new Result(Status.REDIRECT, to, null));
  }

  private static void end(long id, Result r) {
    Page p;
    synchronized (LOCK) {
      p = pages.remove(id);
    }
    if (p != null) main(() -> p.callback.done(r));
  }

  private static void failAll(String why) {
    synchronized (LOCK) {
      for (long id : List.copyOf(pages.keySet())) end(id, new Result(Status.UNAVAILABLE, null, why));
    }
  }

  private static void main(Runnable r) {
    new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    Host.wake();
  }
}
