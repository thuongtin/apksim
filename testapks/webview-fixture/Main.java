package test.webview;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Looper;
import android.os.Message;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebHistoryItem;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.Collections;

/** One WebView, driven by links, that tells the log of every call it gets. */
public class Main extends Activity {
  WebView web, popup;
  FrameLayout root;
  boolean trustAll;

  static void say(String s) {
    System.err.println("FIX " + s.replace("\n", "\\n"));
  }

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    root = new FrameLayout(this);
    setContentView(root);
    web = make();
    root.addView(web, new FrameLayout.LayoutParams(-1, -1));
    root.setOnApplyWindowInsetsListener((v, i) -> i);
  }

  @Override protected void onResume() {
    super.onResume();
    say("resume");
  }

  @Override protected void onNewIntent(Intent i) {
    command(i.getData());
  }

  WebView make() {
    WebView w = new WebView(this);
    w.getSettings().setJavaScriptEnabled(true);
    w.getSettings().setDomStorageEnabled(true);
    w.getSettings().setSupportMultipleWindows(true);
    w.addJavascriptInterface(new App(), "App");
    w.setWebViewClient(new Client());
    w.setWebChromeClient(new Chrome());
    w.setDownloadListener((url, agent, disposition, mime, length) -> say("download " + disposition + " " + mime + " " + length));
    return w;
  }

  void command(Uri u) {
    String a = u.getQueryParameter("a"), b = u.getQueryParameter("b");
    CookieManager cookies = CookieManager.getInstance();
    switch (u.getHost()) {
      case "load": web.loadUrl(a, b == null ? Collections.emptyMap() : Collections.singletonMap("X-App", b)); break;
      case "post": web.postUrl(a, b.getBytes()); break;
      case "data": web.loadData(b, a, null); break;
      case "base": web.loadDataWithBaseURL(a, b, "text/html", "utf-8", null); break;
      case "base64": web.loadDataWithBaseURL(a, b, "text/html", "base64", null); break;
      case "twice":  // the same address, before the first is there
        web.loadDataWithBaseURL(a, "<title>First</title>", "text/html", "utf-8", null);
        web.loadDataWithBaseURL(a, b, "text/html", "utf-8", null);
        break;
      case "big":  // longer than any address the engine takes
        String big = b + "<!--" + new String(new char[3 << 20]).replace('\0', 'x') + "-->";
        if (a.equals("data")) web.loadData(big, "text/html", null);
        else web.loadDataWithBaseURL(null, big, "text/html", "utf-8", a);
        break;
      case "url": say("url " + tail(String.valueOf(web.getUrl()))); break;
      case "script": web.evaluateJavascript(a, v -> say("value " + v)); break;
      case "back": web.goBack(); break;
      case "forward": web.goForward(); break;
      case "reload": web.reload(); break;
      case "scroll": web.scrollTo(0, Integer.parseInt(a)); break;
      case "where":
        StringBuilder s = new StringBuilder("where " + web.getScrollY() + " " + web.canGoBack() + " " + web.canGoForward());
        for (int i = 0; i < web.copyBackForwardList().getSize(); i++) {
          WebHistoryItem h = web.copyBackForwardList().getItemAtIndex(i);
          s.append(i == web.copyBackForwardList().getCurrentIndex() ? " *" : " ").append(h.getTitle());
        }
        say(s + "; " + web.getTitle() + "; " + web.getContentHeight());
        break;
      case "pixel":
        Bitmap p = Bitmap.createBitmap(web.getWidth(), web.getHeight(), Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(p);
        c.translate(-web.getScrollX(), -web.getScrollY());
        web.draw(c);
        say("pixel " + Integer.toHexString(p.getPixel(Integer.parseInt(a), Integer.parseInt(b))));
        break;
      case "cookies": say("cookies " + cookies.getCookie(a)); break;
      case "setcookie": cookies.setCookie(a, b, ok -> say("setcookie " + ok + " " + cookies.getCookie(a))); break;
      case "nocookies": cookies.removeAllCookies(ok -> say("nocookies " + ok + " " + cookies.hasCookies())); break;
      case "nostorage": WebStorage.getInstance().deleteAllData(); say("nostorage"); break;
      case "noorigin": WebStorage.getInstance().deleteOrigin(a); say("noorigin"); break;
      case "nostorage-between":  // with no WebView to clear it through
        root.removeView(web);
        web.destroy();
        WebStorage.getInstance().deleteAllData();
        web = make();
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        say("nostorage-between");
        break;
      case "uncache":  // through a view that never had a page
        WebView w = make();
        w.clearCache(true);
        w.destroy();
        say("uncache");
        break;
      case "origins": WebStorage.getInstance().getOrigins(all -> say("origins " + new java.util.TreeSet<Object>(all.keySet()))); break;
      case "wide": web.getSettings().setUseWideViewPort(a.equals("true")); say("wide"); break;
      case "domstorage": web.getSettings().setDomStorageEnabled(a.equals("true")); say("domstorage"); break;
      case "face":
        if (a.equals("true")) web.addJavascriptInterface(new Inner(), "Late");
        else web.removeJavascriptInterface("Late");
        say("face");
        break;
      case "rules": rules(a); break;
      case "accept": cookies.setAcceptCookie(a.equals("true")); say("accept " + cookies.acceptCookie()); break;
      case "third": cookies.setAcceptThirdPartyCookies(web, a.equals("true")); say("third " + cookies.acceptThirdPartyCookies(web)); break;
      case "agent": say("agent " + web.getSettings().getUserAgentString() + " | " + WebSettings.getDefaultUserAgent(this) + " | " + WebView.getCurrentWebViewPackage().versionName
          + " | " + android.os.Build.VERSION.RELEASE + "; " + android.os.Build.MODEL + " Build/" + android.os.Build.ID); break;
      case "say": web.getSettings().setUserAgentString(a); say("say"); break;
      case "dialogs": web.setWebChromeClient(new WebChromeClient()); say("dialogs"); break;
      case "cachemode": web.getSettings().setCacheMode(Integer.parseInt(a)); say("cachemode"); break;
      case "block": web.getSettings().setBlockNetworkLoads(a.equals("true")); say("block"); break;
      case "erase":  // as a keyboard does: how much, before and after the cursor, and what it writes next
        InputConnection k = web.onCreateInputConnection(new EditorInfo());
        String[] n = a.split(" ");
        if (a.equals("cut")) k.performContextMenuAction(android.R.id.cut);
        else if (a.equals("mend")) {  // a word written wrong, taken back and written again, over and over
          for (int i = 0; i < 20; i++) {
            k.commitText("teh", 1);
            k.deleteSurroundingText(3, 0);
            k.commitText("the ", 1);
          }
        } else if (n.length > 2) k.deleteSurroundingTextInCodePoints(Integer.parseInt(n[0]), Integer.parseInt(n[1]));
        else k.deleteSurroundingText(Integer.parseInt(n[0]), Integer.parseInt(n[1]));
        if (b != null) k.commitText(b, 1);
        say("erase");
        break;
      case "trust": trustAll = true; say("trust"); break;
      case "destroy": root.removeView(web); web.destroy(); web = make(); root.addView(web, new FrameLayout.LayoutParams(-1, -1)); say("destroyed"); break;
      case "hook":
        try {
          hook();
        } catch (ReflectiveOperationException e) {
          say("hook " + e);
          break;
        }
        root.removeView(web);
        web.destroy();
        web = make();
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        say("hook " + hooked[0] + " " + hooked[1]);
        break;
      default: say("no command " + u.getHost());
    }
  }

  final int[] hooked = new int[2];

  /**
   * As an app that stands in front of every WebView's client does it: its own provider in the factory's field (hidden API,
   * so by reflection), which hands each new view a provider of its own, which swaps the client the app's other code sets.
   */
  void hook() throws ReflectiveOperationException {
    Class<?> factory = Class.forName("android.webkit.WebViewFactory");
    Method get = factory.getDeclaredMethod("getProvider");
    get.setAccessible(true);
    Object real = get.invoke(null);
    Field field = factory.getDeclaredField("sProviderInstance");
    field.setAccessible(true);
    field.set(null, standIn(real, (p, m, args) -> {
      Object made = call(real, m, args);
      if (!m.getName().equals("createWebView")) return made;
      hooked[0]++;
      return standIn(made, (p2, m2, args2) -> {
        if (m2.getName().equals("setWebViewClient")) {
          hooked[1]++;
          args2[0] = new Client() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
              if (!"/from-hook".equals(r.getUrl().getPath())) return super.shouldInterceptRequest(v, r);
              return new WebResourceResponse("text/html", "utf-8",
                  new ByteArrayInputStream("<title>Hooked</title><script>var token = 'from the hook'</script>".getBytes()));
            }
          };
        }
        return call(made, m2, args2);
      });
    }));
  }

  static Object call(Object on, Method m, Object[] args) throws Throwable {
    try {
      return m.invoke(on, args);
    } catch (InvocationTargetException e) {
      throw e.getCause();
    }
  }

  static Object standIn(Object real, InvocationHandler h) {
    java.util.Set<Class<?>> all = new java.util.LinkedHashSet<>();
    for (Class<?> c = real.getClass(); c != null; c = c.getSuperclass()) Collections.addAll(all, c.getInterfaces());
    return Proxy.newProxyInstance(real.getClass().getClassLoader(), all.toArray(new Class<?>[0]), h);
  }

  /** What a CookieManager keeps to, before a page and behind one (issue 916). Its answers to callbacks come after the call. */
  void rules(String o) {
    CookieManager c = CookieManager.getInstance();
    StringBuilder s = new StringBuilder("rules");
    ValueCallback<Boolean> told = ok -> s.append(' ').append(ok);
    c.removeAllCookies(null);
    c.setAcceptCookie(false);
    c.setCookie(o, "refused=1", told);
    c.setAcceptCookie(true);
    c.setCookie(o, "=", told);
    c.setCookie(o, "far=1; Domain=elsewhere.test", told);
    s.append(' ').append(c.hasCookies());
    c.setCookie("http://a.site.test/", "wide=1; Domain=site.test");
    c.setCookie("http://a.site.test/", "narrow=1");
    c.setCookie("https://a.site.test/", "safe=1; Secure; Path=/deep");
    s.append(" / ").append(c.getCookie("http://a.site.test/deep")).append(" / ").append(c.getCookie("http://b.site.test/"));
    s.append(" / ").append(c.getCookie("https://a.site.test/deep/er")).append(" / ").append(c.getCookie("https://a.site.test/deeper"));
    c.removeAllCookies(told);
    c.removeAllCookies(told);
    c.setCookie(o, "year=1; Expires=Mon, 1 Jan 40 00:00:00 GMT");  // a Sunday, a day of one digit, a year of two
    c.setCookie(o, "short=1; Max-Age=1");
    c.setCookie(o, "gone=1");
    c.setCookie(o, "gone=; Max-Age=0");
    c.setCookie(o, "session=1");
    s.append(" / ").append(c.getCookie(o));
    c.removeSessionCookies(told);
    s.append(" / ").append(c.getCookie(o));
    web.postDelayed(() -> {
      s.append(" / ").append(c.getCookie(o));
      c.removeAllCookies(ok -> {
        c.setCookie(o, "after=1");
        say(s + " / " + c.getCookie(o));
      });
    }, 1100);
  }

  static class App {
    @JavascriptInterface public void slow(int ms) { android.os.SystemClock.sleep(ms); }
    @JavascriptInterface public int add(int a, int b) { return a + b; }
    @JavascriptInterface public String echo(String s) { return s; }
    @JavascriptInterface public String thread() { return Thread.currentThread().getName() + " " + (Looper.myLooper() == Looper.getMainLooper()); }
    @JavascriptInterface public String join(String[] a) { return String.join("+", a); }
    @JavascriptInterface public int fail() { throw new IllegalStateException("from the app"); }
    @JavascriptInterface public Inner inner() { return new Inner(); }
    @JavascriptInterface public void note(String s) { say("note " + s); }
    public String hidden() { return "not for the page"; }
  }

  static class Inner {
    @JavascriptInterface public String name() { return "inner"; }
  }

  static String tail(String url) {  // without the port, which differs from run to run
    if (!url.startsWith("http")) return url.length() > 100 ? url.substring(0, 20) + "... " + url.length() : url;
    String s = Uri.parse(url).getSchemeSpecificPart();
    return s.substring(s.indexOf('/', 2));
  }

  class Client extends WebViewClient {
    @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
      say("override " + tail(r.getUrl().toString()) + " redirect=" + r.isRedirect() + " gesture=" + r.hasGesture() + " main=" + r.isForMainFrame());
      return r.getUrl().toString().contains("taken") || r.getUrl().getScheme().equals("other.app");
    }

    @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
      if ("/throws".equals(r.getUrl().getPath())) throw new IllegalStateException("from the interceptor");
      if ("/torn".equals(r.getUrl().getPath())) {
        return new WebResourceResponse("text/html", "utf-8", new InputStream() {
          @Override public int read() { throw new IllegalStateException("from the stream"); }
        });
      }
      if (!"/from-app".equals(r.getUrl().getPath())) return null;
      say("intercept " + r.getMethod() + " " + r.isForMainFrame() + " " + (Looper.myLooper() == Looper.getMainLooper())
          + " " + r.getRequestHeaders().get("Content-Type") + " " + r.getRequestHeaders().get("X-App"));
      return new WebResourceResponse("text/plain", "utf-8", 201, "Made", Collections.singletonMap("X-From", "app"),
          new ByteArrayInputStream("made by the app".getBytes()));
    }

    @Override public void onPageStarted(WebView v, String url, Bitmap icon) { say("started " + tail(url)); }
    @Override public void onPageCommitVisible(WebView v, String url) { say("visible " + tail(url)); }
    @Override public void onPageFinished(WebView v, String url) { say("finished " + tail(url)); }

    @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
      say("error " + e.getErrorCode() + " " + e.getDescription() + " " + tail(r.getUrl().toString()));
    }

    @Override public void onReceivedHttpError(WebView v, WebResourceRequest r, WebResourceResponse e) {
      say("httperror " + e.getStatusCode() + " " + r.getMethod() + " " + tail(r.getUrl().toString()));
    }

    @Override public void onReceivedSslError(WebView v, SslErrorHandler h, SslError e) {
      say("sslerror " + e.getPrimaryError());
      if (trustAll) h.proceed();
      else h.cancel();
    }

    @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
      say("gone " + d.didCrash());
      return true;
    }
  }

  class Chrome extends WebChromeClient {
    @Override public void onReceivedTitle(WebView v, String t) { say("title " + t); }

    @Override public boolean onJsAlert(WebView v, String url, String m, JsResult r) {
      say("alert " + m);
      r.confirm();
      return true;
    }

    @Override public boolean onJsConfirm(WebView v, String url, String m, JsResult r) {
      r.cancel();
      return true;
    }

    @Override public boolean onJsPrompt(WebView v, String url, String m, String d, JsPromptResult r) {
      r.confirm(m + d + "!");
      return true;
    }

    @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> files, FileChooserParams p) {
      say("choose " + p.getMode() + " " + String.join(",", p.getAcceptTypes()));
      File f = new File(getCacheDir(), "chosen.txt");
      try {
        Files.write(f.toPath(), "from the app".getBytes());
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
      files.onReceiveValue(new Uri[] {Uri.fromFile(f)});
      return true;
    }

    @Override public boolean onCreateWindow(WebView v, boolean dialog, boolean gesture, Message m) {
      say("window " + gesture);
      popup = make();
      popup.setVisibility(View.GONE);
      root.addView(popup, new FrameLayout.LayoutParams(-1, -1));
      ((WebView.WebViewTransport) m.obj).setWebView(popup);
      m.sendToTarget();
      return true;
    }

    @Override public void onCloseWindow(WebView v) { say("windowclosed " + (v == popup)); }
  }
}
