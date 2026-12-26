package dev.apksim.web;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.ServiceWorkerController;
import android.webkit.TokenBindingService;
import android.webkit.TracingController;
import android.webkit.ValueCallback;
import android.webkit.WebIconDatabase;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewDatabase;
import android.webkit.WebViewFactoryProvider;
import android.webkit.WebViewProvider;
import dev.apksim.webview.WebViewAgent;
import java.util.List;

/** What the framework's WebView classes are made of here, where a device loads its WebView package. */
final class WebProvider implements WebViewFactoryProvider, WebViewFactoryProvider.Statics {
  private static WebProvider instance;

  static synchronized WebProvider get() {
    if (instance == null) instance = new WebProvider();
    return instance;
  }

  @Override
  public Statics getStatics() {
    return this;
  }

  @Override
  public WebViewProvider createWebView(WebView view, WebView.PrivateAccess access) {
    return new WebViewImpl(view, access);
  }

  @Override
  public GeolocationPermissions getGeolocationPermissions() {
    return WebServices.Geolocation.INSTANCE;
  }

  @Override
  public CookieManager getCookieManager() {
    return CookieManager.getInstance();
  }

  @Override
  public TokenBindingService getTokenBindingService() {
    return null;
  }

  @Override
  public TracingController getTracingController() {
    return dev.apksim.webview.WebViewShadows.tracing();
  }

  @Override
  public ServiceWorkerController getServiceWorkerController() {
    return dev.apksim.webview.WebViewShadows.workers();
  }

  @Override
  @SuppressWarnings("deprecation")
  public WebIconDatabase getWebIconDatabase() {
    return WebServices.Icons.INSTANCE;
  }

  @Override
  public WebStorage getWebStorage() {
    return WebServices.Storage.INSTANCE;
  }

  @Override
  public WebViewDatabase getWebViewDatabase(Context context) {
    return WebViewDatabase.getInstance(context);
  }

  /** Use the same settings bridge as WebKit, without changing the engine or its network policy. */
  @Override
  public ClassLoader getWebViewClassLoader() {
    return dev.apksim.webview.SupportLibGlue.LOADER;
  }

  @Override
  public String findAddress(String text) {
    return null;
  }

  @Override
  public String getDefaultUserAgent(Context context) {
    return WebViewAgent.of(context);
  }

  @Override
  public void freeMemoryForTests() {}

  @Override
  public void setWebContentsDebuggingEnabled(boolean on) {}

  @Override
  public void clearClientCertPreferences(Runnable done) {
    if (done != null) dev.apksim.WebViews.main(done);
  }

  @Override
  public void enableSlowWholeDocumentDraw() {}

  @Override
  public Uri[] parseFileChooserResult(int result, Intent data) {
    if (result != android.app.Activity.RESULT_OK || data == null) return null;
    ClipData clip = data.getClipData();
    if (data.getData() == null && clip != null) {
      Uri[] all = new Uri[clip.getItemCount()];
      for (int i = 0; i < all.length; i++) all[i] = clip.getItemAt(i).getUri();
      return all;
    }
    return data.getData() == null ? null : new Uri[] {data.getData()};
  }

  @Override
  public void initSafeBrowsing(Context context, ValueCallback<Boolean> callback) {
    if (callback != null) dev.apksim.WebViews.main(() -> callback.onReceiveValue(false));
  }

  @Override
  public void setSafeBrowsingWhitelist(List<String> hosts, ValueCallback<Boolean> callback) {
    if (callback != null) dev.apksim.WebViews.main(() -> callback.onReceiveValue(false));
  }

  @Override
  public Uri getSafeBrowsingPrivacyPolicyUrl() {
    return Uri.EMPTY;
  }
}
