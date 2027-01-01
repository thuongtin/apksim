package dev.apksim.webview;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.webkit.IWebViewUpdateService;
import android.webkit.JsResult;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewFactoryProvider;
import java.lang.reflect.Proxy;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowViewGroup;
import org.robolectric.shadows.ShadowWebSettings;
import org.robolectric.util.ReflectionHelpers;

/**
 * What gives android.webkit.WebView its pages on a Mac (SimRunner.addLazyShadows): the framework's own WebView class
 * runs, not Robolectric's stand-in for it, and the provider it asks WebViewFactory for makes {@link SimWebView}s.
 * Named in SimRunner as strings: an app that never makes a WebView loads none of this package.
 */
public final class WebViewShadows {
  private WebViewShadows() {}

  @Implements(WebSettings.class)
  public static class ShadowSimWebSettings extends ShadowWebSettings {
    @Implementation
    protected static String getDefaultUserAgent(Context context) {
      return WebViewAgent.of(context);
    }
  }

  /** In place of Robolectric's two, whose cancel() tells nobody: here the framework's own code runs. */
  @Implements(JsResult.class)
  public static class ShadowSimJsResult {}

  /** In place of Robolectric's ShadowWebView, which answers every method itself: here WebView's own code runs. */
  @Implements(WebView.class)
  public static class ShadowSimWebView extends ShadowViewGroup {
    /** The update service's (InstallState.standInWebView). WebView's own code asks only a device with the webview feature. */
    @Implementation
    protected static PackageInfo getCurrentWebViewPackage() throws RemoteException {
      IWebViewUpdateService updates = IWebViewUpdateService.Stub.asInterface(ServiceManager.getService("webviewupdate"));
      return updates == null ? null : updates.getCurrentWebViewPackage();
    }
  }

  @Implements(className = "android.webkit.WebViewFactory", isInAndroidSdk = false)
  public static class ShadowSimWebViewFactory {
    private static final WebViewFactoryProvider PROVIDER = factory();

    /** The app's own when it put one in the factory's field, as a device answers (AppsWebViewProvider). */
    @Implementation
    protected static WebViewFactoryProvider getProvider() {
      WebViewFactoryProvider apps = dev.apksim.AppsWebViewProvider.get();
      return apps != null ? apps : PROVIDER;
    }

    private static WebViewFactoryProvider.Statics statics(WebViewFactoryProvider.Statics empty) {
      return (WebViewFactoryProvider.Statics) Proxy.newProxyInstance(WebViewShadows.class.getClassLoader(),
          new Class<?>[] {WebViewFactoryProvider.Statics.class}, (self, method, args) -> switch (method.getName()) {
            case "getSafeBrowsingPrivacyPolicyUrl" -> Uri.EMPTY;
            default -> method.invoke(empty, args);
          });
    }
  }

  private static WebProfile.Locations locations;

  private static synchronized WebProfile.Locations locations() {
    if (locations == null) locations = new WebProfile.Locations();
    return locations;
  }

  /** Makes the WebViews, with the settings bridge; the rest (cookies, storage) goes on being Robolectric's, or an empty answer. */
  private static WebViewFactoryProvider factory() {
    WebViewFactoryProvider empty = ReflectionHelpers.createDeepProxy(WebViewFactoryProvider.class);
    WebViewFactoryProvider.Statics statics = ShadowSimWebViewFactory.statics(empty.getStatics());
    return (WebViewFactoryProvider) Proxy.newProxyInstance(WebViewShadows.class.getClassLoader(),
        new Class<?>[] {WebViewFactoryProvider.class}, (self, method, args) -> switch (method.getName()) {
          case "createWebView" -> SimWebView.provider((WebView) args[0], (WebView.PrivateAccess) args[1]);
          case "getStatics" -> statics;
          case "getWebViewClassLoader" -> SupportLibGlue.LOADER;
          case "getGeolocationPermissions" -> locations();
          case "getServiceWorkerController" -> SimServiceWorkers.get();
          case "getTracingController" -> SimTracing.get();
          default -> method.invoke(empty, args);
        });
  }

  // Process-wide controllers do not load a page or choose an engine.
  public static android.webkit.TracingController tracing() {
    return SimTracing.get();
  }

  public static android.webkit.ServiceWorkerController workers() {
    return SimServiceWorkers.get();
  }

  /** What an app set for the whole process goes with its test (SimRunner's resetState). */
  public static void reset() {
    locations = null;
    WebProfile.reset();
    SimServiceWorkers.reset();
    SimTracing.reset();
  }
}
