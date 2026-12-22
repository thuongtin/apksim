package dev.apksim.legacyhttp;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

/**
 * Legacy HTTP fixture (scripts/legacy-http-check.sh), one app under three manifests. Where a device gives the app the
 * shared library org.apache.http.legacy (packages .declared and .old), the library's classes are there, ahead of the
 * app's own copy of one, and an exchange over loopback works. Without it (.undeclared) they are not there and the app's
 * own copy answers. A failure throws, so the launch ends with the uncaught-exception status.
 */
public class Main extends Activity {
  @Override
  protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    boolean library = !getPackageName().endsWith(".undeclared");
    boolean own = false;
    try {
      Class.forName("org.apache.http.util.EncodingUtils").getMethod("whose");
      own = true;
    } catch (NoSuchMethodException e) {
      // the library's
    } catch (ClassNotFoundException e) {
      throw new IllegalStateException("legacyhttp: neither copy of EncodingUtils", e);
    }
    if (own == library) throw new IllegalStateException("legacyhttp: EncodingUtils is the " + (own ? "app's" : "library's"));
    String result;
    if (library) {
      result = Exchange.run();
    } else {
      try {
        Class.forName("org.apache.http.protocol.HttpRequestHandler");
        throw new IllegalStateException("legacyhttp: the library is there without a uses-library");
      } catch (ClassNotFoundException e) {
        result = "no library";
      }
    }
    Log.i("legacyhttp", "legacyhttp: ok (" + result + ")");
    TextView text = new TextView(this);
    text.setText(result);
    setContentView(text);
  }
}
