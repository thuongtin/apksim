package dev.apksim.web;

import android.content.pm.PackageInfo;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Resetter;

/**
 * The framework's own WebView on apksim's provider ({@link WebProvider}). Its rows in SimRunner.BASE_SHADOWS take the
 * place of Robolectric's stand-ins, which answer for the view without a page. Lazy: an app without WebViews loads
 * none of it but the package's name.
 */
public final class WebShadows {
  /**
   * Robolectric's data of an object whose framework CLASS is the instrumented one: the accessor is synthetic, so javac
   * asks every subclass compiled here to declare it (RemoteProviders.Remote).
   */
  static Object data(Class<?> type, Object o) {
    try {
      return type.getDeclaredField("__robo_data__").get(o);
    } catch (ReflectiveOperationException e) {
      return null;
    }
  }

  private WebShadows() {}

  @Implements(WebView.class)
  public static class ShadowSimWebView extends org.robolectric.shadows.ShadowViewGroup {
    private static PackageInfo installed;

    public static void setCurrentWebViewPackage(PackageInfo p) {
      installed = p;
    }

    @Implementation
    protected static PackageInfo getCurrentWebViewPackage() {
      return installed;
    }

    @Resetter
    public static void reset() {
      installed = null;
    }
  }

  @Implements(className = "android.webkit.WebViewFactory")
  public static class ShadowSimWebViewFactory {
    @Implementation
    protected static android.webkit.WebViewFactoryProvider getProvider() {
      return WebProvider.get();
    }
  }

  /** The framework's own: its instance is the provider's. */
  @Implements(WebStorage.class)
  public static class ShadowPlainWebStorage {}

  /** The framework's own: the default user agent is the provider's. */
  @Implements(WebSettings.class)
  public static class ShadowPlainWebSettings {}

  /** The framework's own: Robolectric's cancel() only notes the call, and the page would wait for its answer for ever. */
  @Implements(android.webkit.JsResult.class)
  public static class ShadowPlainJsResult {}

  @Implements(android.webkit.JsPromptResult.class)
  public static class ShadowPlainJsPromptResult extends ShadowPlainJsResult {}

  /** Between tests. */
  public static void resetEngine() {
    WebEngine.reset();
    WebPage.reset();
  }
}
