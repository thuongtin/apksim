package dev.apksim;

import android.webkit.WebViewFactoryProvider;
import java.lang.reflect.Field;

/**
 * The provider an app put in WebViewFactory.sProviderInstance itself. A device's getProvider answers that field before
 * anything else, so an app that wraps the WebView's provider in one of its own at startup (to stand between every
 * WebView and its clients) gets its WebViews made there. Nothing in apksim sets the field: both engines' factory
 * shadows ask here first, and make the views themselves when it is empty.
 */
public final class AppsWebViewProvider {
  private AppsWebViewProvider() {}

  private static Field field;

  public static WebViewFactoryProvider get() {
    try {
      Field f = field;
      if (f == null) {
        f = Class.forName("android.webkit.WebViewFactory").getDeclaredField("sProviderInstance");
        f.setAccessible(true);
        field = f;
      }
      return (WebViewFactoryProvider) f.get(null);
    } catch (ReflectiveOperationException | RuntimeException e) {
      return null;
    }
  }
}
