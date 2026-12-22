package dev.apksim;

import android.app.Application;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import apksim.relocated.com.google.common.net.InternetDomainName;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.DateTimeException;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Resetter;
import org.robolectric.shadows.ShadowCookieManager;

/**
 * Replaces Robolectric's RoboCookieManager with an RFC 6265-compliant CookieManager that defaults acceptCookie() to
 * true, enforces Domain and Path attributes, reports accurately whether removeAllCookies/removeSessionCookies removed
 * anything, and persists non-session cookies across runs in the app's data directory on flush(). While the app has a
 * WebView's engine running ({@code dev.apksim.web.WebCookies}) the cookies are the engine's, one store with the pages':
 * what the app sets or removes goes there, and the list here is read back from it before it is used or saved.
 */
@Implements(CookieManager.class)
public class ShadowSimCookieManager extends ShadowCookieManager {
  private static SimCookieManager instance;

  /** The running engine's store, in the DevTools protocol's words (CookieParam, Cookie). Any thread. */
  public interface Engine {
    /** What it holds, everything set before included, or null when it cannot say yet. */
    JSONArray cookies();

    void set(JSONArray cookies);

    void clear();
  }

  private static volatile Engine engine;

  /** ENGINE is the store from now on (null: the list here is, again). Answers what it is to start with. */
  public static JSONArray use(Engine e) {
    engine = e;
    SimCookieManager m = (SimCookieManager) getInstance();
    synchronized (m.store) {
      m.purgeExpiredLocked(System.currentTimeMillis());
      return SimCookieManager.toEngine(m.store);
    }
  }

  @Implementation
  protected static synchronized CookieManager getInstance() {
    if (instance == null) {
      instance = new SimCookieManager();
      instance.load();
    }
    return instance;
  }

  @Resetter
  public static synchronized void reset() {
    instance = null;
    engine = null;
    ShadowCookieManager.resetCookies();
  }

  private static final class SimCookieManager extends android.webkit.RoboCookieManager {
    private static final long SESSION = Long.MIN_VALUE;
    private static final String STORE_FILE = "apksim-cookies.tsv";
    private static final String[] MONTHS = {
        "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"
    };

    private final List<Cookie> store = new ArrayList<>();
    private final Map<WebView, Boolean> thirdParty = Collections.synchronizedMap(new WeakHashMap<>());
    private volatile boolean accept = true;
    private volatile boolean allowFileScheme = false;

    private static final class Cookie {
      final String name;
      final String value;
      final String domain;
      final boolean hostOnly;
      final String path;
      final boolean secure;
      final boolean httpOnly;
      final long expiresAt; // SESSION for session cookies, else epoch millis
      final String sameSite; // Strict, Lax, None or "" (not said)
      final String partition; // the engine's partitionKey as JSON (partition()), or ""

      Cookie(String name, String value, String domain, boolean hostOnly, String path,
          boolean secure, boolean httpOnly, long expiresAt, String sameSite, String partition) {
        this.sameSite = sameSite;
        this.partition = partition;
        this.name = name;
        this.value = value;
        this.domain = domain;
        this.hostOnly = hostOnly;
        this.path = path;
        this.secure = secure;
        this.httpOnly = httpOnly;
        this.expiresAt = expiresAt;
      }

      Cookie ended() {
        return new Cookie(name, value, domain, hostOnly, path, secure, httpOnly, 0, sameSite, partition);
      }

      boolean isExpired(long now) {
        return expiresAt != SESSION && expiresAt <= now;
      }

      boolean isPersistent(long now) {
        return expiresAt != SESSION && expiresAt > now;
      }

      String headerPair() {
        return name.isEmpty() ? value : name + "=" + value;
      }
    }

    private static final class ParsedUrl {
      final String scheme;
      final String host;
      final String path;

      ParsedUrl(String scheme, String host, String path) {
        this.scheme = scheme;
        this.host = host;
        this.path = path;
      }
    }

    /** A partition key as the engine says it, always written alike: two of them are the same as text. */
    private static String partition(String topLevelSite, boolean crossSiteAncestor) {
      try {
        return new JSONObject().put("topLevelSite", topLevelSite).put("hasCrossSiteAncestor", crossSiteAncestor).toString();
      } catch (JSONException e) {
        throw new IllegalArgumentException(e);
      }
    }

    /** The partition of a page of U's own site, the one an app reads and writes, as Chromium's cookie_manager.cc has it. */
    private static String ownPartition(ParsedUrl u) {
      String site = u.host;
      try {
        InternetDomainName n = InternetDomainName.from(u.host);
        if (n.isUnderPublicSuffix()) site = n.topPrivateDomain().toString();
        else if (!n.hasPublicSuffix() && n.parts().size() > 1) {  // a last part nobody runs is a suffix too
          site = String.join(".", n.parts().subList(n.parts().size() - 2, n.parts().size()));
        }
      } catch (IllegalArgumentException e) {
        // an address: its own site
      }
      return partition(u.scheme.toLowerCase(Locale.ROOT) + "://" + site, false);
    }

    private static JSONArray toEngine(List<Cookie> cookies) {
      JSONArray out = new JSONArray();
      for (Cookie c : cookies) {
        try {
          JSONObject o = new JSONObject().put("name", c.name).put("value", c.value).put("path", c.path)
              .put("secure", c.secure).put("httpOnly", c.httpOnly);
          // A cookie of one host only has no domain there, but an address.
          if (!c.hostOnly) o.put("domain", "." + c.domain);
          o.put("url", (c.secure ? "https://" : "http://") + c.domain + "/");
          if (c.expiresAt != SESSION) o.put("expires", c.expiresAt / 1000.0);
          if (!c.sameSite.isEmpty()) o.put("sameSite", c.sameSite);
          if (!c.partition.isEmpty()) o.put("partitionKey", new JSONObject(c.partition));
          out.put(o);
        } catch (JSONException e) {
          // a partition key that is not one: without the cookie
        }
      }
      return out;
    }

    /** The list as the engine has it now, when there is one that answers. */
    private void refresh() {
      Engine e = engine;
      JSONArray all = e == null ? null : e.cookies();
      if (all == null) return;
      List<Cookie> now = new ArrayList<>();
      for (int i = 0; i < all.length(); i++) {
        JSONObject o = all.optJSONObject(i);
        String domain = o.optString("domain");
        JSONObject partition = o.optJSONObject("partitionKey");
        now.add(new Cookie(o.optString("name"), o.optString("value"), domain.startsWith(".") ? domain.substring(1) : domain,
            !domain.startsWith("."), o.optString("path", "/"), o.optBoolean("secure"), o.optBoolean("httpOnly"),
            o.optBoolean("session") ? SESSION : (long) (o.optDouble("expires") * 1000), o.optString("sameSite"),
            partition == null ? "" : partition(partition.optString("topLevelSite"), partition.optBoolean("hasCrossSiteAncestor"))));
      }
      synchronized (store) {
        store.clear();
        store.addAll(now);
      }
    }

    @Override
    public void setAcceptCookie(boolean accept) {
      this.accept = accept;
    }

    @Override
    public boolean acceptCookie() {
      return accept;
    }

    @Override
    public void setAcceptThirdPartyCookies(WebView webview, boolean accept) {
      if (webview != null) thirdParty.put(webview, accept);
    }

    @Override
    public boolean acceptThirdPartyCookies(WebView webview) {
      Boolean v = webview == null ? null : thirdParty.get(webview);
      return v != null && v;
    }

    @Override
    public void setCookie(String url, String value) {
      setCookie(url, value, null);
    }

    @Override
    public void setCookie(String url, String value, ValueCallback<Boolean> callback) {
      boolean stored = storeCookie(url, value);
      if (callback != null) callback.onReceiveValue(stored);
    }

    private boolean storeCookie(String url, String header) {
      if (!accept || url == null || header == null) return false;
      ParsedUrl u = parseUrl(url);
      if (u == null) return false;
      if ("file".equalsIgnoreCase(u.scheme) && !allowFileScheme) return false;

      String[] parts = header.split(";");
      String first = parts[0].trim();
      if (first.isEmpty()) return false;
      String name;
      String value;
      int eq = first.indexOf('=');
      if (eq < 0) {
        name = "";
        value = first;
      } else {
        name = first.substring(0, eq).trim();
        value = first.substring(eq + 1).trim();
      }
      if (name.isEmpty() && value.isEmpty()) return false;

      long now = System.currentTimeMillis();
      String domainAttr = null;
      String pathAttr = null;
      boolean secure = false;
      boolean httpOnly = false;
      boolean hasMaxAge = false;
      long maxAgeExpires = SESSION;
      long expiresAttr = SESSION;
      String sameSite = "";
      boolean partitioned = false;

      for (int i = 1; i < parts.length; i++) {
        String attr = parts[i].trim();
        if (attr.isEmpty()) continue;
        int aeq = attr.indexOf('=');
        String attrName = (aeq < 0 ? attr : attr.substring(0, aeq)).trim().toLowerCase(Locale.ROOT);
        String attrVal = aeq < 0 ? "" : attr.substring(aeq + 1).trim();
        switch (attrName) {
          case "domain" -> {
            if (!attrVal.isEmpty()) domainAttr = attrVal;
          }
          case "path" -> {
            if (attrVal.startsWith("/")) pathAttr = attrVal;
          }
          case "secure" -> secure = true;
          case "samesite" -> sameSite = switch (attrVal.toLowerCase(Locale.ROOT)) {
            case "strict" -> "Strict";
            case "lax" -> "Lax";
            case "none" -> "None";
            default -> "";
          };
          case "httponly" -> httpOnly = true;
          case "partitioned" -> partitioned = true;
          case "max-age" -> {
            Long secs = parseMaxAge(attrVal);
            if (secs != null) {
              hasMaxAge = true;
              if (secs <= 0) {
                maxAgeExpires = 0L;
              } else {
                long delta = secs > (Long.MAX_VALUE - now) / 1000L ? Long.MAX_VALUE - now : secs * 1000L;
                maxAgeExpires = now + delta;
              }
            }
          }
          case "expires" -> {
            Long parsed = parseExpires(attrVal);
            if (parsed != null) expiresAttr = parsed;
          }
          default -> {}
        }
      }

      if (partitioned && !secure) return false;

      String domain;
      boolean hostOnly;
      if (domainAttr != null) {
        String d = domainAttr.startsWith(".") ? domainAttr.substring(1) : domainAttr;
        d = d.toLowerCase(Locale.ROOT);
        if (d.isEmpty() || !domainMatches(u.host, d)) return false;
        domain = d;
        hostOnly = false;
      } else {
        domain = u.host;
        hostOnly = true;
      }

      String path = pathAttr != null ? pathAttr : defaultPath(u.path);
      long expiresAt = hasMaxAge ? maxAgeExpires : expiresAttr;
      Cookie cookie = new Cookie(name, value, domain, hostOnly, path, secure, httpOnly, expiresAt, sameSite,
          partitioned ? ownPartition(u) : "");

      synchronized (store) {
        purgeExpiredLocked(now);
        store.removeIf(c -> c.name.equals(cookie.name) && c.domain.equals(cookie.domain) && c.path.equals(cookie.path)
            && c.partition.equals(cookie.partition));
        if (!cookie.isExpired(now)) {
          store.add(cookie);
        }
      }
      Engine e = engine;
      if (e != null) e.set(toEngine(List.of(cookie)));  // one that has expired removes the one there
      return true;
    }

    @Override
    public String getCookie(String url) {
      return getCookie(url, false);
    }

    @Override
    public String getCookie(String url, boolean privateBrowsing) {
      if (url == null) return null;
      ParsedUrl u = parseUrl(url);
      if (u == null) return null;
      refresh();
      boolean isHttps = "https".equalsIgnoreCase(u.scheme);
      long now = System.currentTimeMillis();
      List<Cookie> matched = new ArrayList<>();
      String own = null;
      synchronized (store) {
        purgeExpiredLocked(now);
        for (Cookie c : store) {
          if (c.secure && !isHttps) continue;
          if (c.hostOnly ? !u.host.equals(c.domain) : !domainMatches(u.host, c.domain)) continue;
          if (!pathMatches(u.path, c.path)) continue;
          if (!c.partition.isEmpty()) {
            if (own == null) own = ownPartition(u);
            if (!c.partition.equals(own)) continue;  // what the host has in other sites' pages
          }
          matched.add(c);
        }
      }
      if (matched.isEmpty()) return null;
      matched.sort((a, b) -> Integer.compare(b.path.length(), a.path.length()));
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < matched.size(); i++) {
        if (i > 0) sb.append("; ");
        sb.append(matched.get(i).headerPair());
      }
      return sb.toString();
    }

    @Override
    public void removeSessionCookie() {
      removeSessionCookies(null);
    }

    @Override
    public void removeSessionCookies(ValueCallback<Boolean> callback) {
      refresh();
      boolean removed;
      long now = System.currentTimeMillis();
      Engine e = engine;
      synchronized (store) {
        purgeExpiredLocked(now);
        removed = store.removeIf(c -> {
          if (c.expiresAt != SESSION) return false;
          // Each by itself: the engine sets none of a list that has one it refuses, and pages go on setting others.
          if (e != null) e.set(toEngine(List.of(c.ended())));
          return true;
        });
      }
      if (callback != null) callback.onReceiveValue(removed);
    }

    @Override
    public void removeAllCookie() {
      removeAllCookies(null);
    }

    @Override
    public void removeAllCookies(ValueCallback<Boolean> callback) {
      refresh();
      boolean removed;
      long now = System.currentTimeMillis();
      Engine e = engine;
      if (e != null) e.clear();
      synchronized (store) {
        purgeExpiredLocked(now);
        removed = !store.isEmpty();
        store.clear();
        deleteStoreFile();
      }
      if (callback != null) callback.onReceiveValue(removed);
    }

    @Override
    public boolean hasCookies() {
      return hasCookies(false);
    }

    @Override
    public boolean hasCookies(boolean privateBrowsing) {
      refresh();
      long now = System.currentTimeMillis();
      synchronized (store) {
        purgeExpiredLocked(now);
        return !store.isEmpty();
      }
    }

    @Override
    public void removeExpiredCookie() {
      long now = System.currentTimeMillis();
      synchronized (store) {
        purgeExpiredLocked(now);
      }
    }

    @Override
    public void flush() {
      Path file = storeFile();
      if (file == null) return;
      refresh();
      long now = System.currentTimeMillis();
      List<String> lines = new ArrayList<>();
      synchronized (store) {
        purgeExpiredLocked(now);
        Base64.Encoder enc = Base64.getEncoder();
        for (Cookie c : store) {
          if (!c.isPersistent(now)) continue;
          lines.add(String.join("\t",
              c.domain,
              c.hostOnly ? "1" : "0",
              enc.encodeToString(c.path.getBytes(StandardCharsets.UTF_8)),
              c.secure ? "1" : "0",
              c.httpOnly ? "1" : "0",
              Long.toString(c.expiresAt),
              enc.encodeToString(c.name.getBytes(StandardCharsets.UTF_8)),
              enc.encodeToString(c.value.getBytes(StandardCharsets.UTF_8)),
              c.sameSite,
              enc.encodeToString(c.partition.getBytes(StandardCharsets.UTF_8))));
        }
      }
      try {
        if (lines.isEmpty()) {
          Files.deleteIfExists(file);
          return;
        }
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tmp = file.resolveSibling(STORE_FILE + ".tmp");
        Files.write(tmp, lines, StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (IOException ignored) {
      }
    }

    @Override
    protected boolean allowFileSchemeCookiesImpl() {
      return allowFileScheme;
    }

    @Override
    protected void setAcceptFileSchemeCookiesImpl(boolean accept) {
      this.allowFileScheme = accept;
    }

    private void purgeExpiredLocked(long now) {
      store.removeIf(c -> c.isExpired(now));
    }

    private void load() {
      Path file = storeFile();
      if (file == null || !Files.isRegularFile(file)) return;
      long now = System.currentTimeMillis();
      Base64.Decoder dec = Base64.getDecoder();
      try {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        synchronized (store) {
          for (String line : lines) {
            String[] cols = line.split("\t", -1);
            if (cols.length != 8 && cols.length != 10) continue;  // 8: before the last two were kept
            try {
              String domain = cols[0];
              boolean hostOnly = "1".equals(cols[1]);
              String path = new String(dec.decode(cols[2]), StandardCharsets.UTF_8);
              boolean secure = "1".equals(cols[3]);
              boolean httpOnly = "1".equals(cols[4]);
              long expiresAt = Long.parseLong(cols[5]);
              String name = new String(dec.decode(cols[6]), StandardCharsets.UTF_8);
              String value = new String(dec.decode(cols[7]), StandardCharsets.UTF_8);
              if (expiresAt > now) {
                store.add(new Cookie(name, value, domain, hostOnly, path, secure, httpOnly, expiresAt,
                    cols.length < 10 ? "" : cols[8],
                    cols.length < 10 ? "" : new String(dec.decode(cols[9]), StandardCharsets.UTF_8)));
              }
            } catch (IllegalArgumentException ignored) {
            }
          }
        }
      } catch (IOException ignored) {
      }
    }

    private static Path storeFile() {
      Application app = RuntimeEnvironment.getApplication();
      if (app == null || app.getDataDir() == null) return null;
      return app.getDataDir().toPath().resolve(STORE_FILE);
    }

    private static void deleteStoreFile() {
      Path file = storeFile();
      if (file == null) return;
      try {
        Files.deleteIfExists(file);
      } catch (IOException ignored) {
      }
    }

    private static ParsedUrl parseUrl(String raw) {
      String s = raw.trim();
      if (s.isEmpty()) return null;
      if (!s.contains("://")) s = "http://" + s;
      try {
        URI uri = URI.create(s);
        String scheme = uri.getScheme() == null ? "http" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
          if ("file".equals(scheme)) {
            host = "";
          } else {
            return null;
          }
        } else {
          host = host.toLowerCase(Locale.ROOT);
        }
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) path = "/";
        return new ParsedUrl(scheme, host, path);
      } catch (IllegalArgumentException e) {
        return null;
      }
    }

    private static boolean domainMatches(String requestHost, String cookieDomain) {
      if (requestHost.equals(cookieDomain)) return true;
      if (isIpAddress(requestHost)) return false;
      return requestHost.endsWith("." + cookieDomain);
    }

    private static boolean isIpAddress(String host) {
      if (host.indexOf(':') >= 0) return true; // IPv6
      int dots = 0;
      for (int i = 0; i < host.length(); i++) {
        char c = host.charAt(i);
        if (c == '.') dots++;
        else if (c < '0' || c > '9') return false;
      }
      return dots == 3;
    }

    private static String defaultPath(String requestPath) {
      if (requestPath == null || requestPath.isEmpty() || requestPath.charAt(0) != '/') return "/";
      int lastSlash = requestPath.lastIndexOf('/');
      return lastSlash <= 0 ? "/" : requestPath.substring(0, lastSlash);
    }

    private static boolean pathMatches(String requestPath, String cookiePath) {
      if (requestPath.equals(cookiePath)) return true;
      if (requestPath.startsWith(cookiePath)) {
        if (cookiePath.endsWith("/")) return true;
        return requestPath.charAt(cookiePath.length()) == '/';
      }
      return false;
    }

    private static Long parseMaxAge(String val) {
      if (val.isEmpty()) return null;
      int start = val.charAt(0) == '-' ? 1 : 0;
      if (start == val.length()) return null;
      for (int i = start; i < val.length(); i++) {
        char c = val.charAt(i);
        if (c < '0' || c > '9') return null;
      }
      try {
        return Long.parseLong(val);
      } catch (NumberFormatException e) {
        return val.charAt(0) == '-' ? Long.MIN_VALUE : Long.MAX_VALUE;
      }
    }

    /** RFC 6265 section 5.1.1 cookie-date parser. */
    private static Long parseExpires(String val) {
      if (val.isEmpty()) return null;
      int hour = -1, minute = -1, second = -1;
      int day = -1, month = -1, year = -1;
      int n = val.length();
      int i = 0;
      while (i < n) {
        while (i < n && isDateDelim(val.charAt(i))) i++;
        int start = i;
        while (i < n && !isDateDelim(val.charAt(i))) i++;
        if (start == i) break;
        String tok = val.substring(start, i);
        if (hour < 0 && tok.indexOf(':') > 0) {
          String[] hms = tok.split(":");
          if (hms.length == 3) {
            int h = parseDigits(hms[0], 1, 2);
            int m = parseDigits(hms[1], 1, 2);
            int s = parseDigits(hms[2], 1, 2);
            if (h >= 0 && m >= 0 && s >= 0) {
              hour = h;
              minute = m;
              second = s;
              continue;
            }
          }
        }
        if (day < 0) {
          int d = parseDigits(tok, 1, 2);
          if (d >= 1 && d <= 31) {
            day = d;
            continue;
          }
        }
        if (month < 0 && tok.length() >= 3) {
          String prefix = tok.substring(0, 3).toLowerCase(Locale.ROOT);
          for (int m = 0; m < MONTHS.length; m++) {
            if (MONTHS[m].equals(prefix)) {
              month = m + 1;
              break;
            }
          }
          if (month > 0) continue;
        }
        if (year < 0) {
          int y = parseDigits(tok, 2, 4);
          if (y >= 0 && (tok.length() == 2 || tok.length() == 4)) {
            year = y;
          }
        }
      }
      if (year >= 70 && year <= 99) year += 1900;
      else if (year >= 0 && year <= 69) year += 2000;
      if (day < 1 || day > 31 || year < 1601 || month < 1 || hour < 0 || hour > 23 || minute > 59 || second > 59) {
        return null;
      }
      try {
        return ZonedDateTime.of(year, month, day, hour, minute, second, 0, ZoneOffset.UTC).toInstant().toEpochMilli();
      } catch (DateTimeException e) {
        return null;
      }
    }

    private static boolean isDateDelim(char c) {
      return c == 0x09 || (c >= 0x20 && c <= 0x2F) || (c >= 0x3B && c <= 0x40)
          || (c >= 0x5B && c <= 0x60) || (c >= 0x7B && c <= 0x7E);
    }

    private static int parseDigits(String s, int minLen, int maxLen) {
      if (s.length() < minLen || s.length() > maxLen) return -1;
      int v = 0;
      for (int i = 0; i < s.length(); i++) {
        char c = s.charAt(i);
        if (c < '0' || c > '9') return -1;
        v = v * 10 + (c - '0');
      }
      return v;
    }
  }
}
