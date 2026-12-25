package dev.apksim.webview;

import android.content.Context;
import android.os.Build;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What a WebView says it is, the same from either engine (docs/internals/webview.md): an Android WebView ("wv") of the
 * package InstallState.standInWebView shows, on this device. Not the Mac's engine, which no Android app has.
 */
public final class WebViewAgent {
  private WebViewAgent() {}

  public static String of(Context context) {
    return "Mozilla/5.0 (Linux; Android " + Build.VERSION.RELEASE + "; " + Build.MODEL + " Build/" + Build.ID + "; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/"
        + Mac.CHROMIUM + (mobile(context) ? " Mobile" : "") + " Safari/537.36";
  }

  /** The same as client hints (navigator.userAgentData, Sec-CH-UA), in the form of the DevTools protocol's UserAgentMetadata. */
  public static JSONObject hints(Context context) {
    String major = Mac.CHROMIUM.substring(0, Mac.CHROMIUM.indexOf('.'));
    try {
      return new JSONObject(Map.of("platform", "Android", "platformVersion", Build.VERSION.RELEASE, "architecture", "", "model", Build.MODEL,
          "mobile", mobile(context), "fullVersion", Mac.CHROMIUM))
          .put("brands", brands(major, "99")).put("fullVersionList", brands(Mac.CHROMIUM, "99.0.0.0"));
    } catch (JSONException e) {
      throw new AssertionError(e);  // no number among them
    }
  }

  /** Chromium's own list has a made-up brand in it too, so that sites do not match the whole of it. */
  private static JSONArray brands(String version, String madeUp) throws JSONException {
    return new JSONArray().put(new JSONObject().put("brand", "Chromium").put("version", version))
        .put(new JSONObject().put("brand", "Android WebView").put("version", version))
        .put(new JSONObject().put("brand", "Not?A_Brand").put("version", madeUp));
  }

  private static boolean mobile(Context context) {
    return context.getResources().getConfiguration().smallestScreenWidthDp < 600;
  }
}
