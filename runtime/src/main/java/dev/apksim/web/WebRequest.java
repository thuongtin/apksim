package dev.apksim.web;

import android.net.Uri;
import android.webkit.WebResourceRequest;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import org.json.JSONObject;

/** A request of a page, as WebViewClient hears of it. */
record WebRequest(Uri getUrl, boolean isForMainFrame, boolean isRedirect, boolean hasGesture, String getMethod,
    Map<String, String> getRequestHeaders) implements WebResourceRequest {

  /** From the protocol's Network.Request. */
  static WebRequest of(JSONObject request, boolean main, boolean redirect, boolean gesture) {
    return new WebRequest(Uri.parse(request.optString("url") + request.optString("urlFragment")), main, redirect, gesture,
        request.optString("method", "GET"), headers(request.optJSONObject("headers")));
  }

  static Map<String, String> headers(JSONObject o) {
    Map<String, String> m = new HashMap<>();
    if (o == null) return m;
    for (Iterator<String> i = o.keys(); i.hasNext(); ) {
      String k = i.next();
      m.put(k, o.optString(k));
    }
    return m;
  }
}
