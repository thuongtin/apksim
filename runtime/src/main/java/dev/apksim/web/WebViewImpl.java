package dev.apksim.web;

import static dev.apksim.web.WebEngine.json;

import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Picture;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.net.http.SslCertificate;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.print.PrintDocumentAdapter;
import android.util.Log;
import android.view.DragEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewStructure;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.DownloadListener;
import android.webkit.ValueCallback;
import android.webkit.WebBackForwardList;
import android.webkit.WebChromeClient;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebViewDatabase;
import android.webkit.WebViewProvider;
import android.webkit.WebViewRenderProcess;
import android.webkit.WebViewRenderProcessClient;
import dev.apksim.WebViews;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import org.json.JSONArray;
import org.json.JSONObject;

/** One android.webkit.WebView's calls, handed to its {@link WebPage} and {@link WebSurface}. */
@SuppressWarnings("deprecation")
final class WebViewImpl implements WebViewProvider, WebViewProvider.ViewDelegate, WebViewProvider.ScrollDelegate {
  private static final String STATE = "apksim.webview";

  private final WebView view;
  private final WebView.PrivateAccess access;
  private final WebPage page;
  private final WebSurface surface;
  private WebViewRenderProcessClient renderClient;
  private int rendererPriority = WebView.RENDERER_PRIORITY_IMPORTANT;
  private boolean rendererWaived;

  /** May run from the view's superclass constructor: nothing of the view but its context is there yet. */
  WebViewImpl(WebView view, WebView.PrivateAccess access) {
    this.view = view;
    this.access = access;
    page = new WebPage(view, view.getContext().getApplicationInfo().targetSdkVersion);
    surface = new WebSurface(page, access);
    page.surface = surface;
  }

  /** Also through an app's own provider in front of this one (AppsWebViewProvider): its view delegate is still this. */
  static WebPage pageOf(WebView v) {
    Object p = v.getWebViewProvider();
    if (p != null && !(p instanceof WebViewImpl)) p = ((WebViewProvider) p).getViewDelegate();
    return p instanceof WebViewImpl i ? i.page : null;
  }

  @Override
  public void init(Map<String, Object> interfaces, boolean privateBrowsing) {
    view.setWillNotDraw(false);
    view.setFocusable(true);
    view.setFocusableInTouchMode(true);
    if (interfaces != null) interfaces.forEach((name, o) -> page.bridge.add(o, name));
  }

  @Override
  public ViewDelegate getViewDelegate() {
    return this;
  }

  @Override
  public ScrollDelegate getScrollDelegate() {
    return this;
  }

  // ---------------------------------------------------------------- loading and history

  @Override
  public void loadUrl(String url, Map<String, String> headers) {
    page.loadUrl(url, headers);
  }

  @Override
  public void loadUrl(String url) {
    page.loadUrl(url, null);
  }

  @Override
  public void postUrl(String url, byte[] data) {
    page.postUrl(url, data);
  }

  @Override
  public void loadData(String data, String mime, String encoding) {
    page.loadData(data, mime, encoding);
  }

  @Override
  public void loadDataWithBaseURL(String base, String data, String mime, String encoding, String history) {
    page.loadDataWithBaseURL(base, data, mime, encoding, history);
  }

  @Override
  public void evaluateJavaScript(String script, ValueCallback<String> callback) {
    page.evaluateJavascript(script, callback);
  }

  @Override
  public void stopLoading() {
    page.stopLoading();
  }

  @Override
  public void reload() {
    page.reload();
  }

  @Override
  public boolean canGoBack() {
    return page.canGo(-1);
  }

  @Override
  public void goBack() {
    page.go(-1);
  }

  @Override
  public boolean canGoForward() {
    return page.canGo(1);
  }

  @Override
  public void goForward() {
    page.go(1);
  }

  @Override
  public boolean canGoBackOrForward(int steps) {
    return page.canGo(steps);
  }

  @Override
  public void goBackOrForward(int steps) {
    page.go(steps);
  }

  @Override
  public void clearHistory() {
    page.clearHistory();
  }

  @Override
  public WebBackForwardList copyBackForwardList() {
    return new WebServices.History(page.entries(), page.index());
  }

  @Override
  public String getUrl() {
    return page.url();
  }

  @Override
  public String getOriginalUrl() {
    return page.index() >= 0 && page.index() < page.entries().size() ? page.entries().get(page.index()).original() : page.url();
  }

  @Override
  public String getTitle() {
    return page.title();
  }

  @Override
  public int getProgress() {
    return page.progress();
  }

  /** The addresses, not the pages: a page with data of the app's own is not kept. */
  @Override
  public WebBackForwardList saveState(Bundle to) {
    WebBackForwardList list = copyBackForwardList();
    if (list.getSize() == 0) return null;
    String[] urls = new String[list.getSize()];
    for (int i = 0; i < urls.length; i++) urls[i] = list.getItemAtIndex(i).getUrl();
    Bundle b = new Bundle();
    b.putStringArray("urls", urls);
    b.putInt("index", list.getCurrentIndex());
    to.putBundle(STATE, b);
    return list;
  }

  /** The current page of what was saved is loaded again; the way back is not restored. */
  @Override
  public WebBackForwardList restoreState(Bundle from) {
    Bundle b = from.getBundle(STATE);
    String[] urls = b == null ? null : b.getStringArray("urls");
    if (urls == null || urls.length == 0) return null;
    int index = Math.min(b.getInt("index"), urls.length - 1);
    page.loadUrl(urls[index], null);
    return new WebServices.History(List.of(new WebPage.Entry(0, urls[index], urls[index], "")), 0);
  }

  @Override
  public boolean savePicture(Bundle b, File f) {
    return false;
  }

  @Override
  public boolean restorePicture(Bundle b, File f) {
    return false;
  }

  @Override
  public void saveWebArchive(String file) {
    saveWebArchive(file, false, null);
  }

  @Override
  public void saveWebArchive(String base, boolean auto, ValueCallback<String> callback) {
    String url = page.url();
    page.send("Page.captureSnapshot", null, (r, error) -> WebEngine.POOL.execute(() -> {
      String done = null;
      try {
        if (r != null) {
          Path p = auto ? new File(base, name(url)).toPath() : new File(base).toPath();
          Files.write(p, r.optString("data").getBytes(StandardCharsets.UTF_8));
          done = p.toString();
        }
      } catch (IOException | RuntimeException e) {
        Log.w("WebView", "saveWebArchive: " + e);
      }
      String path = done;
      if (callback != null) WebViews.main(() -> callback.onReceiveValue(path));
    }));
  }

  private static String name(String url) {
    String s = url == null ? "index" : Uri.parse(url).getLastPathSegment();
    return (s == null || s.isEmpty() ? "index" : s.replaceAll("[^A-Za-z0-9._-]", "_")) + ".mht";
  }

  @Override
  public void destroy() {
    page.destroy();
  }

  // ---------------------------------------------------------------- what the app listens to and sets

  @Override
  public void setWebViewClient(WebViewClient c) {
    page.client = c == null ? new WebViewClient() : c;
    page.hasClient = c != null;
  }

  @Override
  public WebViewClient getWebViewClient() {
    return page.client;
  }

  @Override
  public void setWebChromeClient(WebChromeClient c) {
    page.chrome = c;
  }

  @Override
  public WebChromeClient getWebChromeClient() {
    return page.chrome;
  }

  @Override
  public void setDownloadListener(DownloadListener l) {
    page.downloads = l;
  }

  @Override
  public void setFindListener(WebView.FindListener l) {
    page.findListener = l;
  }

  @Override
  public void setPictureListener(WebView.PictureListener l) {}

  @Override
  public void addJavascriptInterface(Object o, String name) {
    page.bridge.add(o, name);
  }

  @Override
  public void removeJavascriptInterface(String name) {
    page.bridge.remove(name);
  }

  @Override
  public WebSettings getSettings() {
    return page.settings;
  }

  @Override
  public WebViewRenderProcess getWebViewRenderProcess() {
    return null;
  }

  @Override
  public void setWebViewRenderProcessClient(Executor e, WebViewRenderProcessClient c) {
    renderClient = c;
  }

  @Override
  public WebViewRenderProcessClient getWebViewRenderProcessClient() {
    return renderClient;
  }

  @Override
  public void setRendererPriorityPolicy(int priority, boolean waived) {
    rendererPriority = priority;
    rendererWaived = waived;
  }

  @Override
  public int getRendererRequestedPriority() {
    return rendererPriority;
  }

  @Override
  public boolean getRendererPriorityWaivedWhenNotVisible() {
    return rendererWaived;
  }

  @Override
  public WebMessagePort[] createWebMessageChannel() {
    Log.w("WebView", "apksim: createWebMessageChannel: nothing sent through these ports arrives");
    return new WebMessagePort[] {new DeadPort(), new DeadPort()};
  }

  private static final class DeadPort extends WebMessagePort {
    public Object $$robo$getData() {
      return WebShadows.data(WebMessagePort.class, this);
    }

    @Override
    public void postMessage(WebMessage message) {}

    @Override
    public void close() {}

    @Override
    public void setWebMessageCallback(WebMessageCallback callback) {}

    @Override
    public void setWebMessageCallback(WebMessageCallback callback, Handler handler) {}
  }

  @Override
  public void postMessageToMainFrame(WebMessage message, Uri origin) {
    if (message.getPorts() != null && message.getPorts().length > 0) Log.w("WebView", "apksim: a message's ports are not passed on");
    String to = origin == null || origin.equals(Uri.EMPTY) ? "*" : origin.toString();
    page.evaluate("((to,data)=>{if(to==='*'||to.replace(/\\/$/,'')===location.origin)"
        + "dispatchEvent(new MessageEvent('message',{data}))})(" + JSONObject.quote(to) + ","
        + JSONObject.quote(message.getData() == null ? "" : message.getData()) + ")", false, null);
  }

  // ---------------------------------------------------------------- the page's picture, position and content

  @Override
  public int getContentHeight() {
    return surface.contentHeight;
  }

  @Override
  public int getContentWidth() {
    return surface.contentWidth;
  }

  @Override
  public float getScale() {
    return surface.density;
  }

  @Override
  public boolean pageUp(boolean top) {
    page.evaluate("scrollBy(0," + (top ? "-1e9" : "24-innerHeight") + ")", true, null);
    return view.getScrollY() > 0;
  }

  @Override
  public boolean pageDown(boolean bottom) {
    page.evaluate("scrollBy(0," + (bottom ? "1e9" : "innerHeight-24") + ")", true, null);
    return view.getScrollY() < surface.range(true) - view.getHeight();
  }

  @Override
  public void flingScroll(int vx, int vy) {
    float d = surface.density;
    page.evaluate("scrollBy({left:" + vx / d / 4 + ",top:" + vy / d / 4 + ",behavior:'smooth'})", true, null);
  }

  @Override
  public void insertVisualStateCallback(long id, WebView.VisualStateCallback callback) {
    page.send("Runtime.evaluate", json("expression",
        "new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(()=>r(1))))", "awaitPromise", true),
        (r, error) -> page.post(() -> callback.onComplete(id)));
  }

  @Override
  public Picture capturePicture() {
    Picture p = new Picture();
    Canvas c = p.beginRecording(view.getWidth(), view.getHeight());
    c.translate(-view.getScrollX(), -view.getScrollY());
    surface.draw(c);
    p.endRecording();
    return p;
  }

  @Override
  public PrintDocumentAdapter createPrintDocumentAdapter(String name) {
    return new WebServices.Print(page, name);
  }

  @Override
  public WebView.HitTestResult getHitTestResult() {
    JSONObject h = surface.hit();
    WebView.HitTestResult r = new WebView.HitTestResult();
    r.setType(h.optInt("t"));
    r.setExtra(h.isNull("x") ? null : h.optString("x"));
    return r;
  }

  @Override
  public void requestFocusNodeHref(Message m) {
    if (m == null) return;
    JSONObject h = surface.hit();
    Bundle b = m.getData();
    b.putString("url", h.has("href") ? h.optString("href") : null);
    b.putString("title", h.has("text") ? h.optString("text") : null);
    b.putString("src", h.has("src") ? h.optString("src") : null);
    m.setData(b);
    m.sendToTarget();
  }

  @Override
  public void requestImageRef(Message m) {
    JSONObject h = surface.hit();
    m.getData().putString("url", h.has("src") ? h.optString("src") : null);
    m.sendToTarget();
  }

  @Override
  public void documentHasImages(Message m) {
    page.evaluate("document.images.length>0", true, v -> page.post(() -> {
      m.arg1 = Boolean.TRUE.equals(v) ? 1 : 0;
      m.sendToTarget();
    }));
  }

  private void find(String js) {
    page.evaluate(js, true, v -> page.post(() -> {
      if (page.findListener != null && v instanceof JSONArray a) page.findListener.onFindResultReceived(a.optInt(0), a.optInt(1), true);
    }));
  }

  @Override
  public int findAll(String text) {
    findAllAsync(text);
    return 0;
  }

  @Override
  public void findAllAsync(String text) {
    find("apksimFind(" + JSONObject.quote(text == null ? "" : text) + ")");
  }

  @Override
  public void findNext(boolean forward) {
    find("apksimFindNext(" + forward + ")");
  }

  @Override
  public void clearMatches() {
    page.evaluate("apksimFind('')", true, null);
  }

  @Override
  public boolean showFindDialog(String text, boolean keyboard) {
    return false;
  }

  @Override
  public void notifyFindDialogDismissed() {
    clearMatches();
  }

  @Override
  public void onPause() {
    surface.pause(true);
  }

  @Override
  public void onResume() {
    surface.pause(false);
  }

  @Override
  public boolean isPaused() {
    return surface.paused();
  }

  @Override
  public void pauseTimers() {}

  @Override
  public void resumeTimers() {}

  @Override
  public void clearCache(boolean disk) {
    WebServices.Storage.INSTANCE.clearCache();  // one cache for all views, whether this one has a page or not
  }

  @Override
  public SslCertificate getCertificate() {
    return page.certificate;
  }

  @Override
  public void setCertificate(SslCertificate c) {
    page.certificate = c;
  }

  @Override
  public void setHttpAuthUsernamePassword(String host, String realm, String user, String password) {
    WebViewDatabase.getInstance(view.getContext()).setHttpAuthUsernamePassword(host, realm, user, password);
  }

  @Override
  public String[] getHttpAuthUsernamePassword(String host, String realm) {
    return WebViewDatabase.getInstance(view.getContext()).getHttpAuthUsernamePassword(host, realm);
  }

  // ---------------------------------------------------------------- calls with nothing to do here

  @Override
  public void setHorizontalScrollbarOverlay(boolean on) {}

  @Override
  public void setVerticalScrollbarOverlay(boolean on) {}

  @Override
  public boolean overlayHorizontalScrollbar() {
    return true;
  }

  @Override
  public boolean overlayVerticalScrollbar() {
    return true;
  }

  @Override
  public int getVisibleTitleHeight() {
    return 0;
  }

  @Override
  public void savePassword(String host, String user, String password) {}

  @Override
  public void setNetworkAvailable(boolean up) {}

  @Override
  public boolean isPrivateBrowsingEnabled() {
    return false;
  }

  @Override
  public void clearView() {
    loadUrl("about:blank");
  }

  @Override
  public void setInitialScale(int percent) {}

  @Override
  public void invokeZoomPicker() {}

  @Override
  public Bitmap getFavicon() {
    return null;
  }

  @Override
  public String getTouchIconUrl() {
    return null;
  }

  @Override
  public void freeMemory() {}

  @Override
  public void clearFormData() {}

  @Override
  public void clearSslPreferences() {}

  @Override
  public void setMapTrackballToArrowKeys(boolean on) {}

  @Override
  public View getZoomControls() {
    return null;
  }

  @Override
  public boolean canZoomIn() {
    return false;
  }

  @Override
  public boolean canZoomOut() {
    return false;
  }

  @Override
  public boolean zoomBy(float factor) {
    return false;
  }

  @Override
  public boolean zoomIn() {
    return false;
  }

  @Override
  public boolean zoomOut() {
    return false;
  }

  @Override
  public void dumpViewHierarchyWithProperties(BufferedWriter out, int level) {}

  @Override
  public View findHierarchyView(String className, int hash) {
    return null;
  }

  // ---------------------------------------------------------------- the view

  @Override
  public void onDraw(Canvas c) {
    surface.draw(c);
  }

  @Override
  public void onMeasure(int w, int h) {
    surface.measure(w, h);
  }

  @Override
  public void onSizeChanged(int w, int h, int ow, int oh) {
    surface.sized(w, h);
  }

  @Override
  public void onAttachedToWindow() {
    surface.visibility();
  }

  @Override
  public void onDetachedFromWindow() {
    surface.visibility();
  }

  @Override
  public void onVisibilityChanged(View changed, int visibility) {
    if (surface != null) surface.visibility();
  }

  @Override
  public void onWindowVisibilityChanged(int visibility) {
    surface.visibility();
  }

  @Override
  public void onConfigurationChanged(Configuration c) {
    surface.metrics();
  }

  @Override
  public void onScrollChanged(int x, int y, int ox, int oy) {
    surface.scrolled(x, y);
  }

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    return surface.touch(e);
  }

  @Override
  public boolean onGenericMotionEvent(MotionEvent e) {
    return surface.generic(e) || access.super_onGenericMotionEvent(e);
  }

  @Override
  public boolean onHoverEvent(MotionEvent e) {
    return access.super_onHoverEvent(e);
  }

  @Override
  public boolean onTrackballEvent(MotionEvent e) {
    return false;
  }

  @Override
  public boolean dispatchKeyEvent(KeyEvent e) {
    return surface.key(e);
  }

  @Override
  public boolean onKeyDown(int code, KeyEvent e) {
    return false;
  }

  @Override
  public boolean onKeyUp(int code, KeyEvent e) {
    return false;
  }

  @Override
  public boolean onKeyMultiple(int code, int count, KeyEvent e) {
    return false;
  }

  @Override
  public boolean onCheckIsTextEditor() {
    return surface.field != null;
  }

  @Override
  public InputConnection onCreateInputConnection(EditorInfo info) {
    if (surface.field == null) return null;
    WebInput.describe(surface.field, info);
    return new WebInput(view, surface, page);
  }

  @Override
  public void setBackgroundColor(int color) {
    surface.backgroundColor(color);
  }

  @Override
  public void setLayoutParams(ViewGroup.LayoutParams p) {
    access.super_setLayoutParams(p);
  }

  @Override
  public boolean setFrame(int l, int t, int r, int b) {
    return access.super_setFrame(l, t, r, b);
  }

  @Override
  public boolean requestFocus(int direction, Rect r) {
    return access.super_requestFocus(direction, r);
  }

  @Override
  public boolean performLongClick() {
    return access.super_performLongClick();
  }

  @Override
  public boolean performAccessibilityAction(int action, Bundle args) {
    return access.super_performAccessibilityAction(action, args);
  }

  @Override
  public WindowInsets onApplyWindowInsets(WindowInsets insets) {
    return access.super_onApplyWindowInsets(insets);
  }

  @Override
  public void onDrawVerticalScrollBar(Canvas c, Drawable bar, int l, int t, int r, int b) {
    access.super_onDrawVerticalScrollBar(c, bar, l, t, r, b);
  }

  @Override
  public Handler getHandler(Handler original) {
    return original;
  }

  @Override
  public View findFocus(View original) {
    return original;
  }

  @Override
  public boolean shouldDelayChildPressedState() {
    return true;
  }

  @Override
  public AccessibilityNodeProvider getAccessibilityNodeProvider() {
    return null;
  }

  @Override
  public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
    info.setScrollable(surface.range(true) > view.getHeight());
  }

  @Override
  public void onInitializeAccessibilityEvent(AccessibilityEvent e) {}

  @Override
  public void onProvideVirtualStructure(ViewStructure s) {}

  @Override
  public void setOverScrollMode(int mode) {}

  @Override
  public void setScrollBarStyle(int style) {}

  @Override
  public void onOverScrolled(int x, int y, boolean cx, boolean cy) {}

  @Override
  public boolean onDragEvent(DragEvent e) {
    return false;
  }

  @Override
  public void onWindowFocusChanged(boolean has) {}

  @Override
  public void onFocusChanged(boolean has, int direction, Rect from) {}

  @Override
  public boolean requestChildRectangleOnScreen(View child, Rect r, boolean immediate) {
    return false;
  }

  @Override
  public void setLayerType(int type, Paint paint) {}

  @Override
  public void preDispatchDraw(Canvas c) {}

  @Override
  public void onStartTemporaryDetach() {}

  @Override
  public void onFinishTemporaryDetach() {}

  @Override
  public void onActivityResult(int request, int result, Intent data) {}

  // ---------------------------------------------------------------- its scroll bars

  @Override
  public int computeHorizontalScrollRange() {
    return surface.range(false);
  }

  @Override
  public int computeHorizontalScrollOffset() {
    return Math.max(0, view.getScrollX());
  }

  @Override
  public int computeVerticalScrollRange() {
    return surface.range(true);
  }

  @Override
  public int computeVerticalScrollOffset() {
    return Math.max(0, view.getScrollY());
  }

  @Override
  public int computeVerticalScrollExtent() {
    return view.getHeight();
  }

  @Override
  public void computeScroll() {}
}
