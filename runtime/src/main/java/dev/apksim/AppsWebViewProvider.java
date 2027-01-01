package dev.apksim;

import android.webkit.WebViewFactoryProvider;
import java.lang.reflect.Field;

/**
 * WebViewFactory.sProviderInstance, as a device's getProvider keeps it: it answers that field before anything else, and
 * writes the provider it made there. So an app that wraps the provider in one of its own at startup (to stand between
 * every WebView and its clients) and puts that in the field gets its WebViews made there. Both engines' factory shadows
 * answer through here. The field is not reset between the tests of one run: a device's process has one Application for
 * all of them, and an app that remembers in a static that it put its provider there would not put it there again.
 */
public final class AppsWebViewProvider {
  private AppsWebViewProvider() {}

  private static Field field;

  /** What the field holds, or {@code own} once it is written there. */
  public static synchronized WebViewFactoryProvider orElse(WebViewFactoryProvider own) {
    try {
      Field f = field;
      if (f == null) {
        f = Class.forName("android.webkit.WebViewFactory").getDeclaredField("sProviderInstance");
        f.setAccessible(true);
        field = f;
      }
      Object now = f.get(null);
      if (now != null) return (WebViewFactoryProvider) now;
      f.set(null, own);
    } catch (ReflectiveOperationException | RuntimeException e) {
      // an android.jar without the field: the views are made here
    }
    return own;
  }
}
