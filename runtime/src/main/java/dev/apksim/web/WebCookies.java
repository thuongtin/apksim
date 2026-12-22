package dev.apksim.web;

import static dev.apksim.web.WebEngine.json;

import android.webkit.CookieManager;
import dev.apksim.ShadowSimCookieManager;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One cookie store for the pages and the app's CookieManager. Between runs the app's file has them (so {@code clear
 * data}, a slot's copy and a WebView's first page all see the same ones); while an engine runs, the engine has.
 */
final class WebCookies {
  private WebCookies() {}

  /** On the engine's writing thread, before its first page: its store becomes the app's. */
  static void fill(WebEngine engine) {
    // From here on a cookie the app sets is sent too, after the ones below: this thread sends them.
    JSONArray all = ShadowSimCookieManager.use(new ShadowSimCookieManager.Engine() {
      @Override
      public JSONArray cookies() {
        JSONObject r = engine.call(null, "Storage.getCookies", null, 3000);
        return r == null ? null : r.optJSONArray("cookies");
      }

      @Override
      public void set(JSONArray cookies) {
        engine.sendFirst("Storage.setCookies", json("cookies", cookies));
        engine.cookiesMayHaveChanged();
      }

      @Override
      public void clear() {
        engine.sendFirst("Storage.clearCookies", null);
        engine.cookiesMayHaveChanged();
      }
    });
    engine.writeAndWait("Storage.clearCookies", null);
    if (all.length() == 0 || engine.writeAndWait("Storage.setCookies", json("cookies", all)) != null) return;
    for (int i = 0; i < all.length(); i++) {  // one of them is refused, and then none is set
      engine.writeAndWait("Storage.setCookies", json("cookies", new JSONArray().put(all.opt(i))));
    }
  }

  /** The engine's cookies into the app's file. */
  static void save() {
    CookieManager.getInstance().flush();
  }
}
