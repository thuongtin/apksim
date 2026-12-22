package dev.apksim.legacyhttp;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import org.apache.http.util.EncodingUtils;

/**
 * Legacy HTTP fixture (scripts/legacy-http-check.sh), one app under three manifests. Where a device gives the app the
 * shared library org.apache.http.legacy (packages .declared and .old), the library's classes are there, ahead of the
 * app's own copy of one, and an exchange over loopback works. Without it (.undeclared) they are not there and the app's
 * own copy answers. A failure throws, so the launch ends with the uncaught-exception status; in a launch with the per-APK
 * AOT cache, or the one that records it, it is only logged, or there would be no cache to launch with. The class is named
 * in the code, not looked up by a string, as that cache takes in what the startup classes name.
 */
public class Main extends Activity {
  @Override
  protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    boolean library = !getPackageName().endsWith(".undeclared");
    boolean own = false;
    try {
      EncodingUtils.class.getMethod("whose");
      own = true;
    } catch (NoSuchMethodException e) {
      // the library's
    }
    String cache = System.getProperty("apksim.apkAot");
    String result;
    try {
      if (own == library) throw new IllegalStateException("legacyhttp: EncodingUtils is the " + (own ? "app's" : "library's"));
      result = library ? Exchange.run() : noLibrary();
      Log.i("legacyhttp", "legacyhttp: ok (" + result + "), AOT cache: " + cache);
    } catch (IllegalStateException e) {
      if (cache == null) throw e;
      result = e.getMessage();
      Log.e("legacyhttp", result + ", AOT cache: " + cache);
    }
    TextView text = new TextView(this);
    text.setText(result);
    setContentView(text);
  }

  private static String noLibrary() {
    try {
      Class.forName("org.apache.http.protocol.HttpRequestHandler");
    } catch (ClassNotFoundException e) {
      return "no library";
    }
    throw new IllegalStateException("legacyhttp: the library is there without a uses-library");
  }
}
