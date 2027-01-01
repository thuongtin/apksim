package dev.apksim.web;

import android.content.pm.PackageInfo;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.webkit.IWebViewUpdateService;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/**
 * The framework's own WebView on apksim's provider ({@link WebProvider}). Its rows in SimRunner.addLazyShadows take
 * the place of Robolectric's stand-ins, which answer for the view without a page. Lazy: an app without WebViews loads
 * none of it.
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
    /** The update service's (InstallState.standInWebView). WebView's own code asks only a device with the webview feature. */
    @Implementation
    protected static PackageInfo getCurrentWebViewPackage() throws RemoteException {
      IWebViewUpdateService updates = IWebViewUpdateService.Stub.asInterface(ServiceManager.getService("webviewupdate"));
      return updates == null ? null : updates.getCurrentWebViewPackage();
    }
  }

  @Implements(className = "android.webkit.WebViewFactory")
  public static class ShadowSimWebViewFactory {
    /**
     * The one an app put in the factory's own field, when it did: a device's getProvider answers that field first, and
     * an app whose provider stands in front of the WebView's (to reach every view's clients) believes it is asked.
     */
    @Implementation
    protected static android.webkit.WebViewFactoryProvider getProvider() {
      android.webkit.WebViewFactoryProvider apps = dev.apksim.AppsWebViewProvider.get();
      return apps != null ? apps : WebProvider.get();
    }
  }

  /** The framework's own: its instance is the provider's. */
  @Implements(WebStorage.class)
  public static class ShadowPlainWebStorage {}

  /** The framework's own: the default user agent is the provider's. */
  @Implements(WebSettings.class)
  public static class ShadowPlainWebSettings {}

  /** Between tests. */
  public static void resetEngine() {
    WebEngine.reset();
    WebPage.reset();
  }
}
