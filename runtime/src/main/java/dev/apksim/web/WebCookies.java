package dev.apksim.web;

import static dev.apksim.web.WebEngine.json;

import android.webkit.CookieManager;
import dev.apksim.ShadowSimCookieManager;
import dev.apksim.ShadowSimCookieManager.Cookie;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One cookie store for the pages and the app's CookieManager, in the DevTools protocol's words (CookieParam, Cookie). Between runs
 * the app's file has them (so {@code clear data}, a slot's copy and a WebView's first page all see the same ones); while an
 * engine runs, the engine has.
 */
final class WebCookies implements ShadowSimCookieManager.Pages {
  private final WebEngine engine;
  /** What {@link #filled} is to send; null: a cookie goes there at once. Guarded by CookieManager's own lock, as every call is. */
  private List<Cookie> filling;

  private WebCookies(WebEngine engine) {
    this.engine = engine;
  }

  /** On the engine's writing thread, before its first page: its store becomes the app's. */
  static void fill(WebEngine engine) {
    // From here on a cookie the app sets is sent too, after the ones there are: this thread sends them.
    ShadowSimCookieManager.share(null, new WebCookies(engine));
  }

  /** The engine's cookies into the app's file. */
  static void save() {
    CookieManager.getInstance().flush();
  }

  @Override
  public void accept(boolean accept) {
    clear();
    filling = accept ? new ArrayList<>() : null;
  }

  @Override
  public boolean set(Cookie c) {
    if (filling != null) filling.add(c);
    else send(List.of(c));
    return true;
  }

  @Override
  public void delete(Cookie c) {
    // Each by itself: the engine sets none of a list that has one it refuses, and pages go on setting others.
    send(List.of(new Cookie(c.name(), c.value(), c.domain(), c.hostOnly(), c.path(), c.secure(), c.httpOnly(), c.sameSite(), 0, c.partition())));
  }

  @Override
  public void clear() {
    engine.inOrder(() -> engine.writeAndWait("Storage.clearCookies", null));
    engine.cookiesMayHaveChanged();
  }

  @Override
  public void filled() {
    List<Cookie> all = filling;
    filling = null;
    if (!all.isEmpty()) send(all);
  }

  private void send(List<Cookie> cookies) {
    JSONArray all = toEngine(cookies);
    engine.inOrder(() -> {
      if (engine.writeAndWait("Storage.setCookies", json("cookies", all)) != null || all.length() < 2) return;
      for (int i = 0; i < all.length(); i++) {  // one of them is refused, and then none is set
        engine.writeAndWait("Storage.setCookies", json("cookies", new JSONArray().put(all.opt(i))));
      }
    });
    engine.cookiesMayHaveChanged();
  }

  private static JSONArray toEngine(List<Cookie> cookies) {
    JSONArray out = new JSONArray();
    for (Cookie c : cookies) {
      try {
        JSONObject o = new JSONObject().put("name", c.name()).put("value", c.value()).put("path", c.path())
            .put("secure", c.secure()).put("httpOnly", c.httpOnly());
        // A cookie of one host only has no domain there, but an address.
        if (!c.hostOnly()) o.put("domain", "." + c.domain());
        o.put("url", (c.secure() ? "https://" : "http://") + c.domain() + "/");
        if (c.expiresAt() != Cookie.SESSION) o.put("expires", c.expiresAt() / 1000.0);
        if (!c.sameSite().isEmpty()) o.put("sameSite", Character.toUpperCase(c.sameSite().charAt(0)) + c.sameSite().substring(1));
        if (!c.partition().isEmpty()) o.put("partitionKey", new JSONObject(c.partition()));
        out.put(o);
      } catch (JSONException e) {
        // a partition key that is not one: without the cookie
      }
    }
    return out;
  }

  @Override
  public All all() {
    JSONObject r = engine.call(null, "Storage.getCookies", null, 3000);
    JSONArray all = r == null ? null : r.optJSONArray("cookies");
    if (all == null) return null;
    List<Cookie> now = new ArrayList<>();
    for (int i = 0; i < all.length(); i++) {
      JSONObject o = all.optJSONObject(i);
      String domain = o.optString("domain");
      JSONObject partition = o.optJSONObject("partitionKey");
      now.add(new Cookie(o.optString("name"), o.optString("value"), domain.startsWith(".") ? domain.substring(1) : domain,
          !domain.startsWith("."), o.optString("path", "/"), o.optBoolean("secure"), o.optBoolean("httpOnly"),
          o.optString("sameSite").toLowerCase(java.util.Locale.ROOT),
          o.optBoolean("session") ? Cookie.SESSION : (long) (o.optDouble("expires") * 1000),
          partition == null ? "" : ShadowSimCookieManager.partition(partition.optString("topLevelSite"), partition.optBoolean("hasCrossSiteAncestor"))));
    }
    return new All(now, false);
  }
}
