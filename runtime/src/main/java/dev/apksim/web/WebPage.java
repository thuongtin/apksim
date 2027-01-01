package dev.apksim.web;

import static dev.apksim.web.WebEngine.json;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetManager;
import android.net.Uri;
import android.net.http.SslCertificate;
import android.net.http.SslError;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.security.NetworkSecurityPolicy;
import android.util.Log;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.HttpAuthHandler;
import android.webkit.JsDialogHelper;
import android.webkit.JsPromptResult;
import android.webkit.MimeTypeMap;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import dev.apksim.WebViews;
import dev.apksim.net.Net;
import dev.apksim.webview.PageScripts;
import dev.apksim.webview.WebViewAgent;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A WebView's page in the engine: what the app loads, what WebViewClient and WebChromeClient hear, and the history
 * (docs/internals/browser.md "WebView"). The app's side is the main thread; the engine's events come on its reading
 * thread and go to the main one in their order through {@link #post}, but for the requests, which a pool answers.
 */
final class WebPage implements WebEngine.Target {
  private static final String TAG = "WebView";
  private static final Set<String> WEB_SCHEMES = Set.of("http", "https", "data", "about", "file", "blob", "javascript", "chrome-error");
  /** Pages with something under way, for {@code settle}. */
  private static final Set<WebPage> LOADING = ConcurrentHashMap.newKeySet();

  /** What the app asked to load. */
  static final class Load {
    final String url;
    final Map<String, String> headers;
    byte[] post;
    /** The page itself, where the app gave it and the engine asks for it: kept as long as the history has it. */
    byte[] data;
    /** Its Content-Type. */
    String mime;
    /** {@link #url} is only what the engine calls it ({@link #LONGEST}): the page has no site, and nobody hears of it. */
    boolean unnamed;
    /** What {@code getUrl} says of it, where that is not {@link #url}. */
    String shownAs;
    /** The method the app called. */
    String by = "loadUrl";

    Load(String url, Map<String, String> headers) {
      this.url = url;
      this.headers = headers;
    }

    String shown() {
      return shownAs != null ? shownAs : url;
    }

    /** Than the address says. */
    boolean bringsMore() {
      return data != null || post != null || !headers.isEmpty();
    }
  }

  /** A navigation of the main frame, by the engine's word for it. */
  private static final class Navigation {
    final String type;
    /** The page said that it would go there. */
    final boolean page;
    /** Whose document it brings: the app's load, or the one that a reload or the history shows again. Null: neither. */
    Load load;

    Navigation(String type, boolean page, Load load) {
      this.type = type;
      this.page = page;
      this.load = load;
    }
  }

  /** The engine takes no longer address. A page of the app's that is one is given to it like a site's. */
  private static final int LONGEST = 2 << 20;
  private static final String UNNAMED = "http://apksim.invalid/";
  /** What a data: page has: scripts, and an origin that is nobody's. */
  private static final String NO_SITE = "sandbox allow-scripts allow-forms allow-modals allow-popups allow-popups-to-escape-sandbox"
      + " allow-pointer-lock allow-downloads allow-top-navigation";

  record Entry(int id, String url, String original, String title) {}

  final WebView view;
  final WebPageSettings settings;
  final WebBridge bridge;
  WebSurface surface;
  WebViewClient client = new WebViewClient();
  boolean hasClient;
  WebChromeClient chrome;
  DownloadListener downloads;
  WebView.FindListener findListener;
  SslCertificate certificate;

  // The main thread's.
  private boolean opened;
  private volatile boolean destroyed;
  /** The app's loads that the engine has not answered. */
  private final ArrayDeque<Load> asked = new ArrayDeque<>();
  private Load latest;
  private final Map<Integer, Load> given = new HashMap<>();
  /** The headers the app gave with an address: as on a device they go with it whenever it is asked for again. */
  private final Map<String, Map<String, String>> extra = new HashMap<>();
  private List<Entry> history = new ArrayList<>();
  private int index = -1;
  private int goingTo = -1;
  private String url, title = "";
  /** The document that has committed and not finished: its address as the callbacks say it. */
  private String unfinished;
  private boolean visibleSaid;
  private int progress = 100;
  private String overrideSettings = "";
  private Boolean thirdParty;  // what the engine was told; null: nothing yet
  private boolean scriptCookies = true;
  private JSONObject windowOpen;
  private long windowOpenAt;
  /** Why there is no page to show, for the notice, or null. */
  String missing;

  // The reading thread's, or guarded.
  private volatile String session, targetId;
  private final List<Command> early = new ArrayList<>();  // guarded by itself, as is the next
  private String never;  // why no session will come
  /** How many commands prepared documents to come, and how many of them the page's process had answered. */
  private final AtomicInteger prepared = new AtomicInteger();
  private volatile int inForce;
  private volatile int stops;
  private volatile Integer isolated;
  private final Set<Integer> worlds = ConcurrentHashMap.newKeySet();
  private boolean firstCommit = true;
  private final Map<String, JSONObject> requests = new ConcurrentHashMap<>();
  private final Map<String, String> failures = new ConcurrentHashMap<>();
  private String committedLoader = "";  // the reading thread's
  /**
   * The app's loads that the engine was told of and has not begun, in that order; guarded by itself, as are the next two.
   * It begins each of them, or answers that it will not, before it looks at the next: so a navigation is known by its
   * loader's id, not by an address, which the engine writes in its own way and which two loads may share.
   */
  private final ArrayDeque<Load> sent = new ArrayDeque<>();
  private final Map<String, Navigation> navigations = new LinkedHashMap<>();
  private String announced;  // where the page said it goes
  private final Map<String, JSONObject> responses = new ConcurrentHashMap<>();
  private volatile WebEngine engine;

  WebPage(WebView view, int targetSdk) {
    this.view = view;
    this.settings = new WebPageSettings(this::settingsChanged, targetSdk, WebViewAgent.of(view.getContext()));
    this.bridge = new WebBridge(this);
  }

  static String busy() {
    for (WebPage p : LOADING) {
      if (p.view.isAttachedToWindow()) return "a WebView's page is loading";
    }
    return null;
  }

  static void reset() {
    LOADING.clear();
  }

  Context context() {
    return view.getContext();
  }

  // ---------------------------------------------------------------- the order of things on the main thread

  private static final class Turn {
    Runnable run;
  }

  private final ArrayDeque<Turn> turns = new ArrayDeque<>();  // guarded by itself

  /** Runs R on the main thread after everything that came before it. */
  void post(Runnable r) {
    fill(reserve(), r);
  }

  /** A place in that order for what an answer of the engine will say. */
  private Turn reserve() {
    Turn t = new Turn();
    synchronized (turns) {
      turns.add(t);
    }
    return t;
  }

  private void fill(Turn t, Runnable r) {
    synchronized (turns) {
      t.run = r;
    }
    WebViews.main(this::turn);
  }

  private void turn() {
    while (true) {
      Runnable r;
      synchronized (turns) {
        Turn t = turns.peek();
        if (t == null || t.run == null) return;
        turns.remove();
        r = t.run;
      }
      if (!destroyed) r.run();
    }
  }

  // ---------------------------------------------------------------- commands

  /** To the page, once there is one. Any thread. */
  void send(String method, JSONObject params, WebEngine.Reply reply) {
    String why;
    synchronized (early) {
      why = never;
      if (session == null && why == null) {
        early.add(new Command(method, params, reply));
        return;
      }
    }
    if (session != null) engine.send(session, method, params, reply);
    else if (reply != null) reply.done(null, why);
  }

  void send(String method, Object... params) {
    send(method, json(params), null);
  }

  private record Command(String method, JSONObject params, WebEngine.Reply reply) {}

  private static final String SCRIPT = "Runtime.evaluate";
  private final ArrayList<Command> heldInput = new ArrayList<>(), droppedInput = new ArrayList<>();
  private boolean dialogOpen;
  private int typing, scripts;  // keys and text, and scripts among them, that the page has not answered

  /**
   * Sends what a person did, in its order. While a dialog of the page's is open, and to the engine a bridge call that
   * waits for its answer is one, the engine drops keys and wheel turns but answers them (RenderWidgetHostImpl's
   * IsIgnoringWebInputEvents): they wait here until it has closed, and one that had crossed with its opening is sent again.
   *
   * <p>A script that edits has its turn too (Runtime.evaluate, in our world of every frame). Scripts and input reach the
   * page by two ways that keep no order between them: text sent right after a script was there before it more often than
   * not. So one waits for the other's answer.
   */
  void input(String method, JSONObject params, WebEngine.Reply reply) {
    synchronized (heldInput) {
      heldInput.add(new Command(method, params, reply));
      sendInput();
    }
  }

  private void sendInput() {
    while (!dialogOpen && scripts == 0 && !heldInput.isEmpty()) {
      if (!heldInput.get(0).method.equals(SCRIPT)) input(heldInput.remove(0));
      else if (typing == 0) script(heldInput.remove(0));
      else return;
    }
  }

  private void input(Command i) {
    boolean key = i.method.equals("Input.dispatchKeyEvent"), drops = key || i.method.equals("Input.dispatchMouseEvent");
    boolean types = key || i.method.equals("Input.insertText") || i.method.equals("Input.imeSetComposition");
    if (types) typing++;
    send(i.method, i.params, (r, error) -> {
      synchronized (heldInput) {
        if (types) typing--;
        if (drops && dialogOpen) {
          droppedInput.add(i);
          return;
        }
        sendInput();
      }
      if (i.reply != null) i.reply.done(r, error);
    });
  }

  private void script(Command i) {
    List<Integer> all = List.copyOf(worlds);
    scripts = all.size();
    for (int w : all) {
      send(SCRIPT, json("expression", i.params.optString("expression"), "returnByValue", true, "contextId", w), (r, error) -> {
        synchronized (heldInput) {
          scripts--;
          sendInput();
        }
        if (i.reply != null) i.reply.done(r, error);
      });
    }
  }

  private void dialogOpen(boolean open) {
    synchronized (heldInput) {
      dialogOpen = open;
      if (open) return;
      heldInput.addAll(0, droppedInput);
      droppedInput.clear();
      sendInput();
    }
  }

  /** {@link #send} for what the next document must find in force from its start. */
  void prepare(String method, JSONObject params, WebEngine.Reply reply) {
    prepared.incrementAndGet();
    send(method, params, reply);
  }

  void prepare(String method, Object... params) {
    prepare(method, json(params), null);
  }

  /**
   * Sends a command that brings another document. Not before the page's process has answered all that prepares one: the
   * browser's process takes a navigation by itself, and a document was there, and its scripts had run, before a process
   * that was still starting had read about the app's interfaces.
   */
  private void navigate(Runnable command) {
    int now = prepared.get(), stop = stops;
    if (now == inForce) {
      command.run();
      return;
    }
    send("Runtime.runIfWaitingForDebugger", null, (r, error) -> {
      if (stop == stops) command.run();
      else post(this::stopped);
      inForce = now;  // only now: the main thread's next one goes after this one
    });
  }

  /** For the app's thread, which cannot go on without the answer; null when none comes in MS. */
  JSONObject call(String method, JSONObject params, long ms) {
    return session == null ? null : engine.call(session, method, params, ms);
  }

  boolean open() {
    return opened;
  }

  boolean destroyed() {
    return destroyed;
  }

  private void ensureOpen() {
    if (opened || destroyed) return;
    opened = true;
    engine = WebEngine.get();
    WebViews.busy = WebPage::busy;
    settingsChanged();
    surface.opened();
    engine.open(this);
  }

  /** This page is the one another page opened. */
  void adopt(String target) {
    opened = true;
    engine = WebEngine.get();
    WebViews.busy = WebPage::busy;
    settingsChanged();
    surface.opened();
    bridge.beforeLoad();
    engine.adopt(target, this);
  }

  @Override
  public void attached(String target, String s) {
    targetId = target;
    WebEngine e = engine;
    if (destroyed) {  // meanwhile, when there was no target to close
      e.close(target, this);
      return;
    }
    e.send(s, "Page.enable", null, null);
    e.send(s, "Runtime.enable", null, null);
    e.send(s, "Network.enable", null, null);
    e.send(s, "Log.enable", null, null);
    e.send(s, "Security.enable", null, null);
    e.send(s, "Security.setOverrideCertificateErrors", json("override", true), null);
    e.send(s, "Page.setInterceptFileChooserDialog", json("enabled", true), null);
    e.send(s, "Runtime.addBinding", json("name", WebScripts.BINDING, "executionContextName", WebScripts.WORLD), null);
    e.send(s, "Page.addScriptToEvaluateOnNewDocument",
        json("source", WebScripts.ISOLATED, "worldName", WebScripts.WORLD, "runImmediately", true), null);
    e.send(s, "Fetch.enable", json("handleAuthRequests", true), null);
    e.device(s, true);
    synchronized (early) {
      session = s;
      WebServices.Storage.INSTANCE.opened(this);
      for (Command c : early) e.send(s, c.method, c.params, c.reply);
      early.clear();
    }
    e.send(s, "Runtime.runIfWaitingForDebugger", null, null);  // a window that a page opened begins only now
  }

  @Override
  public void gone(String reason, boolean crashed) {
    post(() -> ended(reason, crashed));
  }

  /** The engine is missing, or went away: the view says so, and the app hears an error rather than nothing. */
  private void ended(String reason, boolean crashed) {
    missing = reason;
    LOADING.remove(this);
    WebServices.Storage.INSTANCE.closed(this);
    List<Command> unsent;
    synchronized (early) {
      if (session == null) never = reason;
      unsent = List.copyOf(early);
      early.clear();
    }
    for (Command c : unsent) if (c.reply != null) c.reply.done(null, reason);  // evaluateJavascript's caller waits
    surface.ended();
    if (crashed) {
      Log.e(TAG, "the page's process ended: " + reason);
      client.onRenderProcessGone(view, new WebServices.Gone(true));
      return;
    }
    Load last = asked.peekLast();
    WebViews.used("WebView." + (last == null ? "evaluateJavascript" : last.by));
    asked.clear();
    if (last == null) return;
    url = last.shown();
    client.onReceivedError(view, new WebRequest(Uri.parse(last.url), true, false, false, "GET", Map.of()),
        new WebErrors.Failure("apksim: no WebView engine: " + reason));
  }

  void destroy() {
    if (destroyed) return;
    destroyed = true;
    LOADING.remove(this);
    bridge.close();
    WebServices.Storage.INSTANCE.closed(this);
    if (opened) engine.close(targetId, this);
  }

  // ---------------------------------------------------------------- settings

  /** What of the settings the engine has to be told, before the next load or at once. */
  private void settingsChanged() {
    if (!opened) return;
    if (surface != null) surface.metrics();  // the wide viewport
    bridge.changed();  // DOM storage
    String now = settings.getJavaScriptEnabled() + "|" + settings.getUserAgentString() + "|" + settings.getCacheMode() + "|" + cacheOnly() + "|"
        + settings.getDefaultFontSize() + "|" + settings.getDefaultFixedFontSize();
    if (now.equals(overrideSettings)) return;
    overrideSettings = now;
    prepare("Emulation.setScriptExecutionDisabled", "value", !settings.getJavaScriptEnabled());
    Locale locale = Locale.getDefault();
    // The languages are the instance's. Without hints of its own a user agent has none: a WebView's go with its name only.
    prepare("Emulation.setLocaleOverride", "locale", locale.toLanguageTag().replace('-', '_'));
    prepare("Emulation.setTimezoneOverride", "timezoneId", java.util.TimeZone.getDefault().getID());
    prepare("Network.setUserAgentOverride", "userAgent", settings.getUserAgentString(), "acceptLanguage", languages(),
        "userAgentMetadata", settings.saysWebView() ? WebViewAgent.hints(view.getContext()) : null);
    prepare("Network.setCacheDisabled", "cacheDisabled", settings.getCacheMode() == WebSettings.LOAD_NO_CACHE);
    // Offline for its requests alone, so that navigator.onLine stays as it is: the cache still answers, the network does not.
    JSONArray all = new JSONArray();
    if (cacheOnly()) all.put(json("urlPattern", "", "offline", true, "latency", 0, "downloadThroughput", -1, "uploadThroughput", -1));
    prepare("Network.emulateNetworkConditionsByRule", "offline", cacheOnly(), "matchedNetworkConditions", all);
    prepare("Page.setFontSizes", "fontSizes", json("standard", settings.getDefaultFontSize(), "fixed", settings.getDefaultFixedFontSize()));
  }

  /** Nothing past the engine's cache: blocked network loads are the same to Chromium's WebView as the cache mode. */
  private boolean cacheOnly() {
    return settings.getBlockNetworkLoads() || settings.getCacheMode() == WebSettings.LOAD_CACHE_ONLY;
  }

  static String languages() {
    android.os.LocaleList all = android.os.LocaleList.getAdjustedDefault();
    List<String> tags = new ArrayList<>();
    for (int i = 0; i < all.size(); i++) tags.add(all.get(i).toLanguageTag());
    return String.join(",", tags);
  }

  private void beforeLoad() {
    settingsChanged();
    cookieSettings();
    bridge.beforeLoad();
    surface.beforeLoad();
  }

  private void cookieSettings() {
    CookieManager cookies = CookieManager.getInstance();
    boolean others = cookies.acceptThirdPartyCookies(view);
    if (thirdParty == null || others != thirdParty) {
      thirdParty = others;
      prepare("Network.setCookieControls", "enableThirdPartyCookieRestriction", !others,
          "disableThirdPartyCookieMetadata", true, "disableThirdPartyCookieHeuristics", true);
    }
    boolean any = cookies.acceptCookie();
    if (any != scriptCookies) {
      scriptCookies = any;
      prepare("Emulation.setDocumentCookieDisabled", "disabled", !any);
    }
  }

  // ---------------------------------------------------------------- loading

  void loadUrl(String to, Map<String, String> headers) {
    if (to == null || to.isEmpty() || destroyed) return;
    if (to.regionMatches(true, 0, "javascript:", 0, 11)) {
      script(to.substring(11));
      return;
    }
    if (to.equals("about:blank") && !opened) {  // a pool of WebViews is warmed up so: nothing an engine is needed for
      url = to;
      WebViews.main(() -> {
        if (destroyed || opened) return;
        client.onPageStarted(view, to, null);
        client.onPageFinished(view, to);
      });
      return;
    }
    load(new Load(to, headers == null ? Map.of() : new HashMap<>(headers)));
  }

  void postUrl(String to, byte[] body) {
    if (!URLUtil.isNetworkUrl(to)) {
      loadUrl(to, null);
      return;
    }
    Load l = new Load(to, Map.of());
    l.post = body == null ? new byte[0] : body;
    l.by = "postUrl";
    load(l);
  }

  void loadData(String data, String mime, String encoding) {
    String type = mime == null || mime.isEmpty() ? "text/html" : mime, d = data == null ? "" : data;
    boolean base64 = "base64".equals(encoding);
    Load l = new Load("data:" + type + (base64 ? ";base64" : "") + "," + d, Map.of());
    if (l.url.length() > LONGEST) {
      byte[] page = unescaped(d);
      l = unnamed(l.url, base64 ? Base64.getMimeDecoder().decode(page) : page, type);
    }
    l.by = "loadData";
    load(l);
  }

  /** What stands in a data: address, up to its fragment. */
  private static byte[] unescaped(String d) {
    byte[] in = d.getBytes(StandardCharsets.UTF_8);
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(in.length);
    for (int i = 0; i < in.length && in[i] != '#'; i++) {
      int high = in[i] == '%' && i + 2 < in.length ? Character.digit(in[i + 1], 16) : -1;
      int low = high < 0 ? -1 : Character.digit(in[i + 2], 16);
      out.write(low < 0 ? in[i] : high << 4 | low);
      if (low >= 0) i += 2;
    }
    return out.toByteArray();
  }

  private static Load unnamed(String shown, byte[] page, String mime) {
    Load l = new Load(UNNAMED + System.nanoTime(), Map.of());
    l.unnamed = true;
    l.shownAs = shown;
    l.data = page;
    l.mime = mime;
    return l;
  }

  void loadDataWithBaseURL(String base, String data, String mime, String encoding, String historyUrl) {
    String type = mime == null || mime.isEmpty() ? "text/html" : mime;
    String shown = historyUrl == null || historyUrl.isEmpty() ? "about:blank" : historyUrl;
    String scheme = base == null ? "" : scheme(base);
    if (scheme.equals("data")) {
      loadData(data, mime, encoding);
      return;
    }
    // For any other base the text is the page as it is, whatever ENCODING says: so Android has it.
    byte[] page = (data == null ? "" : data).getBytes(StandardCharsets.UTF_8);
    Load l;
    if (scheme.equals("http") || scheme.equals("https") || scheme.equals("file")) {
      l = new Load(base, Map.of());
      l.data = page;
      l.mime = type + "; charset=utf-8";
    } else {
      // Nothing the engine could have as the page's address: a page without one. Its text whole, whatever is in it.
      l = new Load("data:" + type + ";charset=utf-8;base64," + Base64.getEncoder().encodeToString(page), Map.of());
      if (l.url.length() > LONGEST) l = unnamed(shown, page, type + "; charset=utf-8");
    }
    l.shownAs = shown;
    l.by = "loadDataWithBaseURL";
    load(l);
  }

  private void load(Load l) {
    url = l.shown();
    Load before = latest;
    latest = l;
    if (missing != null) {
      missed();
      return;
    }
    ensureOpen();
    if (engine.unavailable != null) WebViews.used("WebView." + l.by);  // now: the app may not live to hear the callback
    beforeLoad();
    String scheme = scheme(l.url);
    if (!WEB_SCHEMES.contains(scheme)) {
      String error = scheme.isEmpty() ? "net::ERR_INVALID_URL" : "net::ERR_UNKNOWN_URL_SCHEME";
      post(() -> failed(l.url, error));
      return;
    }
    // The engine leaves out a load of the address it is just loading, though this one may bring something else.
    boolean again = before != null && LOADING.contains(this) && plain(before.url).equals(plain(l.url))
        && (before.bringsMore() || l.bringsMore());
    asked.add(l);
    begin();
    navigate(() -> {
      if (again) send("Page.stopLoading");
      synchronized (sent) {
        sent.add(l);
      }
      send("Page.navigate", json("url", l.url), (r, error) -> answered(l, r, error));
    });
  }

  /** On the reading thread: the engine has begun to load L, or will not. */
  private void answered(Load l, JSONObject r, String error) {
    synchronized (sent) {
      String loader = r == null ? "" : r.optString("loaderId");
      if (sent.remove(l) && !loader.isEmpty()) navigations.putIfAbsent(loader, new Navigation("", false, l));
    }
    if (engine.ended()) return;  // `ended` tells the app
    post(() -> {
      if (!asked.remove(l) || error == null) return;
      stopped();
      failed(l.url, error.contains("invalid URL") ? "net::ERR_INVALID_URL" : "net::ERR_FAILED");
    });
  }

  /** The app asks for its latest load where there is no engine: the same error every time. */
  private void missed() {
    if (latest == null) return;
    asked.clear();
    asked.add(latest);
    WebViews.main(() -> ended(missing, false));
  }

  private void begin() {
    LOADING.add(this);
    progress(10);
  }

  /** What never gets to be a page: the callbacks of one that failed. */
  private void failed(String address, String error) {
    client.onPageStarted(view, address, null);
    client.onReceivedError(view, new WebRequest(Uri.parse(address), true, false, false, "GET", Map.of()), new WebErrors.Failure(error));
    client.onPageFinished(view, address);
  }

  static String scheme(String url) {
    int colon = url.indexOf(':');
    for (int i = 0; i < colon; i++) {
      char c = url.charAt(i);
      if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || i > 0 && (c >= '0' && c <= '9' || c == '+' || c == '-' || c == '.'))) return "";
    }
    return colon <= 0 ? "" : url.substring(0, colon).toLowerCase(Locale.ROOT);
  }

  private static String plain(String url) {
    int hash = url.indexOf('#');
    String u = hash < 0 ? url : url.substring(0, hash);
    try {
      u = URLDecoder.decode(u.replace("+", "%2B"), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      // a bare % in it: as it is
    }
    return u.endsWith("/") ? u.substring(0, u.length() - 1).toLowerCase(Locale.ROOT) : u.toLowerCase(Locale.ROOT);
  }

  void stopLoading() {
    asked.clear();
    goingTo = -1;
    stops++;
    if (opened) send("Page.stopLoading");
  }

  void reload() {
    if (!opened || destroyed) return;
    if (missing != null) {
      missed();
      return;
    }
    beforeLoad();
    begin();
    boolean fresh = settings.getCacheMode() == WebSettings.LOAD_NO_CACHE;
    navigate(() -> send("Page.reload", "ignoreCache", fresh));
  }

  // ---------------------------------------------------------------- events, on the reading thread

  @Override
  public void event(String method, JSONObject p) {
    switch (method) {
      case "Page.frameStartedNavigating" -> started(p);
      case "Page.frameRequestedNavigation" -> requestedByPage(p);
      case "Page.frameNavigated" -> frameNavigated(p.optJSONObject("frame"));
      case "Page.navigatedWithinDocument" -> {
        if (main(p.optString("frameId"))) {
          withHistory(() -> {
            String to = p.optString("url");
            url = to;
            goingTo = -1;
            client.doUpdateVisitedHistory(view, to, false);
            if (p.optString("navigationType").equals("fragment")) client.onPageFinished(view, to);
          });
        }
      }
      case "Page.domContentEventFired" -> post(() -> {
        progress(70);
        if (unfinished != null && !visibleSaid) {
          visibleSaid = true;
          client.onPageCommitVisible(view, unfinished);
        }
      });
      case "Page.frameStoppedLoading" -> {
        if (main(p.optString("frameId"))) withHistory(this::stopped);
      }
      case "Page.javascriptDialogClosed" -> dialogOpen(false);
      case "Page.javascriptDialogOpening" -> {
        dialogOpen(true);
        if (!bridge.waits(p)) post(() -> dialog(p));
      }
      case "Page.windowOpen" -> post(() -> {
        windowOpen = p;
        windowOpenAt = SystemClock.uptimeMillis();
        if (!settings.supportMultipleWindows() && windowAllowed(p)) {
          evaluate("location.href=" + JSONObject.quote(p.optString("url")), false, null);
        }
      });
      case "apksim.popup" -> post(() -> popup(p.optString("targetId")));
      case "Page.fileChooserOpened" -> post(() -> WebServices.chooseFiles(this, p));
      case "Page.downloadWillBegin" -> post(() -> download(p));
      case "Runtime.executionContextCreated" -> {
        JSONObject c = p.optJSONObject("context");
        JSONObject aux = c.optJSONObject("auxData");
        if (aux == null || !c.optString("name").equals(WebScripts.WORLD)) return;
        worlds.add(c.optInt("id"));
        if (main(aux.optString("frameId"))) isolated = c.optInt("id");
      }
      case "Runtime.executionContextDestroyed" -> worlds.remove(p.optInt("executionContextId"));
      case "Runtime.executionContextsCleared" -> {
        worlds.clear();
        isolated = null;
      }
      case "Runtime.bindingCalled" -> {
        if (p.optString("name").equals(WebScripts.BINDING)) {
          try {
            JSONObject said = new JSONObject(p.optString("payload"));
            post(() -> said(said));
          } catch (JSONException e) {
            // not of our script
          }
        } else {
          bridge.called(p);
        }
      }
      case "Runtime.consoleAPICalled", "Runtime.exceptionThrown", "Log.entryAdded" -> post(() -> console(method, p));
      case "Network.requestWillBeSent" -> requestSent(p);
      case "Network.responseReceived" -> responded(p);
      case "Network.loadingFinished" -> requests.remove(p.optString("requestId"));
      case "Network.loadingFailed" -> loadingFailed(p);
      case "Fetch.requestPaused" -> paused(p);
      case "Fetch.authRequired" -> post(() -> authenticate(p));
      case "Security.certificateError" -> post(() -> certificateError(p));
      case "Inspector.targetCrashed" -> post(() -> ended("it crashed", true));
      default -> { }
    }
  }

  @Override
  public void frame(byte[] image, JSONObject params) {
    surface.frame(image, params);
  }

  private boolean main(String frame) {
    return frame.equals(targetId);
  }

  /** R in its turn, with the history as the engine has it now. The engine's own process answers: a page's script that
   * waits for the app's (an alert) does not hold it up. */
  private void withHistory(Runnable r) {
    Turn t = reserve();
    engine.send(session, "Page.getNavigationHistory", null, (h, error) -> fill(t, () -> {
      if (h != null) history(h);
      r.run();
    }));
  }

  private void history(JSONObject h) {
    JSONArray all = h.optJSONArray("entries");
    List<Entry> now = new ArrayList<>();
    index = h.optInt("currentIndex");
    for (int i = 0; i < all.length(); i++) {
      JSONObject e = all.optJSONObject(i);
      Load l = given.get(e.optInt("id"));
      now.add(new Entry(e.optInt("id"), l != null ? l.shown() : e.optString("url"),
          l != null ? l.shown() : e.optString("userTypedURL"), e.optString("title")));
    }
    history = now;
    given.keySet().retainAll(now.stream().map(Entry::id).toList());
  }

  private void frameNavigated(JSONObject frame) {
    if (frame.has("parentId")) {
      String origin = frame.optString("securityOrigin");
      if (origin.startsWith("http")) storageOf(frame.optString("id"), origin + "/", 1);  // a sandboxed one has none
      return;
    }
    committedLoader = frame.optString("loaderId");
    String failed = frame.optString("unreachableUrl");
    WebServices.Storage.INSTANCE.visited(this, WebServices.Storage.key(failed.isEmpty() ? frame.optString("url") : failed), true);
    Navigation navigation;
    synchronized (sent) {
      navigation = navigations.get(committedLoader);
      if (navigation != null) {  // what was begun before it will not come any more
        for (var i = navigations.keySet().iterator(); !i.next().equals(committedLoader); ) i.remove();
      }
    }
    Turn t = reserve();
    boolean first = firstCommit;
    firstCommit = false;
    String at = failed.isEmpty() ? frame.optString("url") + frame.optString("urlFragment") : failed;
    historyWith(at, committedLoader, 1, h -> {
      if (first) {
        // Before the app's first page is the empty one that the engine began with.
        engine.send(session, "Page.resetNavigationHistory", null, null);
        JSONArray all = h == null ? null : h.optJSONArray("entries");
        if (all != null && all.length() > 1) {
          JSONObject last = all.optJSONObject(h.optInt("currentIndex"));
          h = json("currentIndex", 0, "entries", new JSONArray().put(last));
        }
      }
      JSONObject entries = h;
      fill(t, () -> committed(frame, entries, navigation));
    });
  }

  // It is the page's process that says a document has committed. The engine's own, which is asked about it here, may hear
  // of it a moment later: both ask again, after 1, 2, 4... ms, while the answer is about the document before.
  private static final int PATIENCE = 256;

  private static void after(int ms, Runnable r) {
    CompletableFuture.delayedExecutor(ms, TimeUnit.MILLISECONDS, WebEngine.POOL).execute(r);
  }

  /** The history with the document of LOADER, which is at AT, as its current entry. */
  private void historyWith(String at, String loader, int wait, Consumer<JSONObject> then) {
    engine.send(session, "Page.getNavigationHistory", null, (h, error) -> {
      JSONObject now = h == null ? null : h.optJSONArray("entries").optJSONObject(h.optInt("currentIndex"));
      // It has no history to tell of while a page changes its process.
      boolean early = now == null ? error != null && error.contains("Not attached") : !now.optString("url").equals(at);
      if (early && wait <= PATIENCE && loader.equals(committedLoader)) after(wait, () -> historyWith(at, loader, wait * 2, then));
      else then.accept(h);
    });
  }

  /** Lists the storage of a frame's document, whose key begins with SITE; before it the frame has its parent's, or none. */
  private void storageOf(String frame, String site, int wait) {
    send("Storage.getStorageKeyForFrame", json("frameId", frame), (r, error) -> {
      String key = r == null ? "" : r.optString("storageKey");
      if (key.startsWith(site)) WebServices.Storage.INSTANCE.visited(this, key, false);
      else if (wait <= PATIENCE && !destroyed) after(wait, () -> storageOf(frame, site, wait * 2));
    });
  }

  private void committed(JSONObject frame, JSONObject h, Navigation navigation) {
    String loader = frame.optString("loaderId");
    String address = frame.optString("url") + frame.optString("urlFragment");
    String unreachable = frame.optString("unreachableUrl");
    if (!unreachable.isEmpty()) address = unreachable;
    Load l = navigation == null ? null : navigation.load;
    if (h != null) {
      int id = h.optJSONArray("entries").optJSONObject(h.optInt("currentIndex")).optInt("id");
      boolean same = navigation == null || navigation.type.startsWith("reload") || navigation.type.startsWith("history");
      if (l == null && same) l = given.get(id);  // a data: page asks for nothing
      if (l != null && l.shownAs != null) given.put(id, l);
      else if (!same) given.remove(id);
      history(h);
    }
    boolean named = l != null && l.shownAs != null;
    goingTo = -1;
    url = named ? l.shownAs : address;
    String said = named && (l.data == null || l.unnamed) ? l.shownAs : address;
    title = "";
    unfinished = said;
    visibleSaid = false;
    certificate = certificate(responses.remove(loader));
    LOADING.add(this);
    surface.committed();
    client.onPageStarted(view, said, null);
    client.doUpdateVisitedHistory(view, url, navigation != null && navigation.type.startsWith("reload"));
    if (!unreachable.isEmpty()) {
      String error = failures.remove(loader);
      if (error == null) error = "net::ERR_FAILED";
      evaluate(WebScripts.errorPage(unreachable, error), false, null);
      client.onReceivedError(view, new WebRequest(Uri.parse(unreachable), true, false, gesture(), "GET", Map.of()),
          new WebErrors.Failure(error));
    }
  }

  private void stopped() {
    LOADING.remove(this);
    String done = unfinished;
    unfinished = null;
    if (done != null && index >= 0 && index < history.size()) {
      String t = history.get(index).title();
      titled(t.isEmpty() ? title.isEmpty() ? untitled() : title : t);
    }
    progress(100);
    if (done == null) return;  // a download, or the app took it
    if (!visibleSaid) client.onPageCommitVisible(view, done);
    client.onPageFinished(view, done);
  }

  /** What Android's WebView calls a page without a title: its address, without the scheme. */
  private String untitled() {
    String u = url == null ? "" : url;
    if (u.startsWith("about:") || u.startsWith("data:")) return u;
    int s = u.indexOf("://");
    String rest = s < 0 ? u : u.substring(s + 3);
    return rest.endsWith("/") && rest.indexOf('/') == rest.length() - 1 ? rest.substring(0, rest.length() - 1) : rest;
  }

  private void titled(String t) {
    if (t.equals(title)) return;
    title = t;
    if (chrome != null) chrome.onReceivedTitle(view, t);
  }

  private void progress(int now) {
    if (now == progress) return;
    progress = now;
    if (chrome != null) chrome.onProgressChanged(view, now);
  }

  /** Our script in the page has something to say. */
  private void said(JSONObject o) {
    if (o.has("t")) titled(o.optString("t"));
    else surface.said(o);
  }

  // ---------------------------------------------------------------- navigations the app may take

  /** On the reading thread: a script or a link asks for another document. */
  private void requestedByPage(JSONObject p) {
    String to = p.optString("url");
    boolean main = main(p.optString("frameId"));
    if (main) {
      synchronized (sent) {
        announced = to;
      }
    }
    // Another app's: the engine drops it, and the end of that (loadingFailed) is its onPageFinished.
    if (!WEB_SCHEMES.contains(scheme(to))) post(() -> offered(new WebRequest(Uri.parse(to), main, false, gesture(), "GET", Map.of())));
  }

  /** On the reading thread: whose navigation is it? */
  private void started(JSONObject p) {
    if (!main(p.optString("frameId"))) return;
    String type = p.optString("navigationType"), to = plain(p.optString("url"));
    synchronized (sent) {
      boolean page = announced != null && plain(announced).equals(to);
      announced = null;
      Load l = type.endsWith("Document") && !type.startsWith("history") ? sent.peek() : null;
      if (l != null && page && !plain(l.url).equals(to)) l = null;
      if (l != null) sent.remove();
      navigations.put(p.optString("loaderId"), new Navigation(type, page && l == null, l));
    }
  }

  /** An address of another app's, which nothing here can show when the app does not take it. */
  private void offered(WebRequest r) {
    if (taken(r) || !r.isForMainFrame()) return;
    client.onPageStarted(view, r.getUrl().toString(), null);
    client.onReceivedError(view, r, new WebErrors.Failure("net::ERR_UNKNOWN_URL_SCHEME"));
  }

  private boolean gesture() {
    return surface.touchedRecently();
  }

  /** shouldOverrideUrlLoading, or what Android does for an app without a WebViewClient. */
  private boolean taken(WebRequest r) {
    if (hasClient) return client.shouldOverrideUrlLoading(view, (WebResourceRequest) r);
    String to = r.getUrl().toString();
    if (!r.hasGesture() && !r.isRedirect()) {
      Log.w(TAG, "Denied starting an intent without a user gesture");
      return true;
    }
    if (to.startsWith("about:")) return false;
    try {
      Intent i = Intent.parseUri(to, Intent.URI_INTENT_SCHEME);
      i.addCategory(Intent.CATEGORY_BROWSABLE);
      i.setComponent(null);
      i.setSelector(null);
      if (!(context() instanceof android.app.Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      context().startActivity(i);
      return true;
    } catch (java.net.URISyntaxException | ActivityNotFoundException e) {
      Log.w(TAG, "No application can handle it: " + e.getClass().getSimpleName());
      return false;
    }
  }

  private void requestSent(JSONObject p) {
    String id = p.optString("requestId");
    JSONObject request = p.optJSONObject("request");
    boolean document = p.optString("type").equals("Document") && main(p.optString("frameId"));
    requests.put(id, json("url", request.optString("url"), "method", request.optString("method"),
        "headers", request.optJSONObject("headers"), "main", document));
    String to = request.optString("url") + request.optString("urlFragment");
    // A redirect to another app's scheme, the end of a sign-in: the engine fails it by itself, after this.
    if (document && p.has("redirectResponse") && !WEB_SCHEMES.contains(scheme(to))) {
      post(() -> offered(new WebRequest(Uri.parse(to), true, true, gesture(), "GET", Map.of())));
    }
  }

  private void paused(JSONObject p) {
    boolean document = p.optString("resourceType").equals("Document") && main(p.optString("frameId"));
    if (!document) {
      WebEngine.POOL.execute(() -> answer(p, null, Map.of(), false));
      return;
    }
    Navigation navigation = navigation(p.optString("networkId"));
    post(() -> document(p, navigation != null ? navigation : new Navigation("", true, null)));
  }

  private Navigation navigation(String loader) {
    synchronized (sent) {
      return navigations.get(loader);
    }
  }

  private void document(JSONObject p, Navigation n) {
    cookieSettings();  // the page may go by itself, long after the app's last load
    JSONObject request = p.optJSONObject("request");
    boolean redirect = p.has("redirectedRequestId");
    String to = request.optString("url") + request.optString("urlFragment");
    String address = request.optString("url");
    Load l = redirect ? null : n.load;
    boolean ask = redirect;
    if (l != null) {
      Map<String, String> kept = new HashMap<>(l.headers);
      kept.keySet().removeIf("Referer"::equalsIgnoreCase);  // of this one load only
      if (kept.isEmpty()) extra.remove(address);
      else extra.put(address, kept);
    } else if (!redirect) {
      if (n.type.startsWith("reload") && index >= 0 && index < history.size()) {
        l = given.get(history.get(index).id());
      } else if (n.type.startsWith("history")) {
        if (goingTo >= 0) l = given.get(goingTo);
        else for (Load g : given.values()) if (g.data != null && plain(g.url).equals(plain(to))) l = g;
        goingTo = -1;
      }
      n.load = l;
      ask = request.optString("method").equals("GET") && (n.page || !n.type.startsWith("reload") && !n.type.startsWith("history"));
    }
    WebRequest r = WebRequest.of(request, true, redirect, gesture());
    if (ask && taken(r)) {
      send("Fetch.failRequest", "requestId", p.optString("requestId"), "errorReason", "Aborted");
      return;
    }
    LOADING.add(this);
    progress(10);
    Load given = l;
    Map<String, String> headers = redirect ? Map.of() : l != null && !l.headers.isEmpty() ? l.headers : extra.getOrDefault(address, Map.of());
    WebEngine.POOL.execute(() -> answer(p, given, headers, true));
  }

  // ---------------------------------------------------------------- requests, on the pool

  /** HEADERS: the app's own for this address. */
  private void answer(JSONObject p, Load l, Map<String, String> headers, boolean document) {
    String id = p.optString("requestId");
    byte[] post = l == null ? null : l.post;
    boolean own = post != null || !headers.isEmpty();
    try {
      boolean hinted = memoryHints(p.optJSONObject("request").optJSONObject("headers"));
      JSONObject request = own ? asAsked(p, post != null, headers) : p.optJSONObject("request");
      if (l != null && l.data != null) {
        List<JSONObject> with = new ArrayList<>(List.of(json("name", "Content-Type", "value", l.mime)));
        if (l.unnamed) with.add(json("name", "Content-Security-Policy", "value", NO_SITE));
        fulfill(id, 200, "OK", with, l.data);
        return;
      }
      WebRequest r = WebRequest.of(request, document, p.has("redirectedRequestId"), document && gesture());
      post(() -> client.onLoadResource(view, r.getUrl().toString()));
      WebResourceResponse given;
      try {
        given = client.shouldInterceptRequest(view, (WebResourceRequest) r);
      } catch (Throwable e) {
        // Chromium's WebView throws it again on the main thread, where it ends the app.
        send("Fetch.failRequest", "requestId", id, "errorReason", "Failed");
        WebViews.main(() -> WebPage.<RuntimeException>rethrow(e));
        return;
      }
      if (given == null && scheme(request.optString("url")).equals("file")) given = file(r.getUrl());
      if (given != null) {
        fulfill(id, given);
        return;
      }
      String why = refused(p, r);
      if (why != null) {
        failures.put(p.optString("networkId"), why);
        send("Fetch.failRequest", "requestId", id, "errorReason",
            why.equals("net::ERR_INTERNET_DISCONNECTED") ? "InternetDisconnected" : "BlockedByClient");
        return;
      }
      JSONObject go = json("requestId", id);
      if (own || hinted) {
        if (post != null) go.put("method", "POST").put("postData", Base64.getEncoder().encodeToString(post));
        JSONArray list = new JSONArray();
        WebRequest.headers(request.optJSONObject("headers")).forEach((k, v) -> list.put(json("name", k, "value", v)));
        go.put("headers", list);
      }
      send("Fetch.continueRequest", go, null);
    } catch (FileNotFoundException e) {
      failures.put(p.optString("networkId"), "net::ERR_FILE_NOT_FOUND");
      send("Fetch.failRequest", "requestId", id, "errorReason", "Failed");
    } catch (IOException | JSONException | RuntimeException e) {
      // Whatever the stream of the app's answer throws ends the request and not the app, as on a device.
      Log.w(TAG, "the answer to a request", e);
      send("Fetch.failRequest", "requestId", id, "errorReason", "Failed");
    }
  }

  /** The memory that a server which asked for it (Accept-CH) is told: navigator.deviceMemory's, and not the Mac's. */
  private boolean memoryHints(JSONObject headers) throws JSONException {
    boolean any = false;
    if (headers == null || engine.memoryKb == 0) return false;
    for (String name : List.copyOf(headers.keySet())) {
      if (!name.equalsIgnoreCase("Device-Memory") && !name.equalsIgnoreCase("Sec-CH-Device-Memory")) continue;
      headers.put(name, String.valueOf(PageScripts.memoryGb(engine.memoryKb)));
      any = true;
    }
    return any;
  }

  @SuppressWarnings("unchecked")
  private static <T extends Throwable> void rethrow(Throwable e) throws T {
    throw (T) e;
  }

  /** The engine's request, with the method and the headers of the app's load: what its client is asked about. */
  private JSONObject asAsked(JSONObject p, boolean post, Map<String, String> own) {
    JSONObject request = p.optJSONObject("request");
    Map<String, String> h = WebRequest.headers(request.optJSONObject("headers"));
    own.forEach((k, v) -> {
      h.keySet().removeIf(k::equalsIgnoreCase);
      h.put(k, v);
    });
    if (post) h.put("Content-Type", "application/x-www-form-urlencoded");
    String method = post ? "POST" : request.optString("method");
    JSONObject headers = new JSONObject(h);
    // The errors of it name it so too.
    requests.computeIfPresent(p.optString("networkId"), (k, q) ->
        json("url", q.optString("url"), "method", method, "headers", headers, "main", q.optBoolean("main")));
    return json("url", request.optString("url"), "urlFragment", request.optString("urlFragment"), "method", method, "headers", headers);
  }

  /** Why the app's settings, or the instance's network, do not let R out: the engine's error for it, or null. */
  private String refused(JSONObject p, WebRequest r) {
    String scheme = scheme(r.getUrl().toString());
    if (!scheme.startsWith("http") && !scheme.startsWith("ws")) return null;
    if (Net.offline()) return "net::ERR_INTERNET_DISCONNECTED";
    if (p.optString("resourceType").equals("Image") && (settings.getBlockNetworkImage() || !settings.getLoadsImagesAutomatically())) {
      return "net::ERR_BLOCKED_BY_CLIENT";
    }
    String host = r.getUrl().getHost();
    if (scheme.equals("http") && host != null && !NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host)) {
      return "net::ERR_CLEARTEXT_NOT_PERMITTED";
    }
    return null;
  }

  /** file: addresses are the app's own files; the engine can read none. */
  private WebResourceResponse file(Uri u) throws IOException {
    String path = u.getPath() == null ? "" : u.getPath();
    InputStream in;
    if (path.startsWith("/android_asset/")) {
      in = context().getAssets().open(path.substring("/android_asset/".length()), AssetManager.ACCESS_STREAMING);
    } else if (path.startsWith("/android_res/")) {
      List<String> s = u.getPathSegments();
      if (s.size() != 3) throw new FileNotFoundException(path);
      String type = s.get(1), name = s.get(2);
      int dash = type.indexOf('-'), dot = name.indexOf('.');
      int id = context().getResources().getIdentifier(dot < 0 ? name : name.substring(0, dot), dash < 0 ? type : type.substring(0, dash),
          context().getPackageName());
      if (id == 0) throw new FileNotFoundException(path);
      in = context().getResources().openRawResource(id);
    } else {
      if (!settings.getAllowFileAccess()) {
        return new WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", Map.of(), new ByteArrayInputStream(new byte[0]));
      }
      in = new FileInputStream(new File(path));
    }
    String ext = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    String mime = switch (ext) {
      case "js", "mjs" -> "text/javascript";
      case "json" -> "application/json";
      case "svg" -> "image/svg+xml";
      case "wasm" -> "application/wasm";
      case "woff2" -> "font/woff2";
      default -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
    };
    return new WebResourceResponse(mime == null ? "text/html" : mime, null, in);
  }

  private void fulfill(String id, WebResourceResponse r) throws IOException {
    InputStream data = r.getData();
    byte[] body;
    try (data) {
      body = data == null ? new byte[0] : data.readAllBytes();
    }
    List<JSONObject> headers = new ArrayList<>();
    if (r.getResponseHeaders() != null) {
      r.getResponseHeaders().forEach((k, v) -> {
        if (k != null && !k.equalsIgnoreCase("Content-Type") && !k.equalsIgnoreCase("Set-Cookie")) headers.add(json("name", k, "value", "" + v));
      });
    }
    if (r.getMimeType() != null) {
      headers.add(json("name", "Content-Type", "value",
          r.getMimeType() + (r.getEncoding() == null || r.getMimeType().contains("charset") ? "" : "; charset=" + r.getEncoding())));
    }
    int status = r.getStatusCode() != 0 ? r.getStatusCode() : data == null ? 404 : 200;
    String phrase = r.getReasonPhrase();
    fulfill(id, status, phrase == null || phrase.isEmpty() ? status == 404 ? "Not Found" : "OK" : phrase, headers, body);
  }

  private void fulfill(String id, int status, String phrase, List<JSONObject> headers, byte[] body) {
    send("Fetch.fulfillRequest", "requestId", id, "responseCode", status, "responsePhrase", phrase,
        "responseHeaders", new JSONArray(headers), "body", Base64.getEncoder().encodeToString(body));
  }

  // ---------------------------------------------------------------- answers of the network

  private void responded(JSONObject p) {
    engine.cookiesMayHaveChanged();
    JSONObject response = p.optJSONObject("response");
    String id = p.optString("requestId");
    JSONObject q = requests.get(id);
    boolean document = q != null && q.optBoolean("main");
    if (document) responses.put(id, response);
    int status = response.optInt("status");
    if (status < 400 || q == null) return;
    WebRequest r = WebRequest.of(q, document, false, false);
    String[] type = response.optString("headers").isEmpty() ? new String[] {"", ""} : type(response);
    WebResourceResponse said = new WebResourceResponse(type[0], type[1], status,
        response.optString("statusText").isEmpty() ? "Error" : response.optString("statusText"),
        WebRequest.headers(response.optJSONObject("headers")), new ByteArrayInputStream(new byte[0]));
    post(() -> client.onReceivedHttpError(view, r, said));
  }

  private static String[] type(JSONObject response) {
    String mime = response.optString("mimeType"), charset = response.optString("charset");
    return new String[] {mime, charset.isEmpty() ? "utf-8" : charset};
  }

  private void loadingFailed(JSONObject p) {
    String id = p.optString("requestId");
    JSONObject q = requests.remove(id);
    boolean missed = p.optString("errorText").equals("net::ERR_INTERNET_DISCONNECTED") && cacheOnly() && !Net.offline();
    String text = missed ? "net::ERR_CACHE_MISS" : p.optString("errorText");
    if (q == null) return;
    if (q.optBoolean("main")) {
      if (text.equals("net::ERR_ABORTED")) {
        // Taken by the app, refused by it, stopped or overtaken: Android's WebView says no more of it than that it is
        // finished. One with a response is a download, of which it says nothing, or the page that is shown.
        Navigation n = navigation(id);
        String of = n != null && n.load != null && n.load.unnamed ? n.load.shownAs : q.optString("url");
        if (!responses.containsKey(id) && !id.equals(committedLoader)) post(() -> client.onPageFinished(view, of));
        return;
      }
      failures.putIfAbsent(id, text);  // for the error page, which commits next
      return;
    }
    String own = failures.remove(id);
    if (p.optBoolean("canceled") && own == null || text.equals("net::ERR_ABORTED")) return;
    WebRequest r = WebRequest.of(q, false, false, false);
    post(() -> client.onReceivedError(view, r, new WebErrors.Failure(own != null ? own : text)));
  }

  private static SslCertificate certificate(JSONObject response) {
    JSONObject d = response == null ? null : response.optJSONObject("securityDetails");
    if (d == null) return null;
    return new SslCertificate("CN=" + d.optString("subjectName"), "CN=" + d.optString("issuer"),
        new Date((long) (d.optDouble("validFrom") * 1000)), new Date((long) (d.optDouble("validTo") * 1000)));
  }

  private void certificateError(JSONObject p) {
    int event = p.optInt("eventId");
    String type = p.optString("errorType");  // without the net:: of the others
    int kind = switch (type) {
      case "ERR_CERT_COMMON_NAME_INVALID" -> SslError.SSL_IDMISMATCH;
      case "ERR_CERT_DATE_INVALID" -> SslError.SSL_DATE_INVALID;
      case "ERR_CERT_AUTHORITY_INVALID" -> SslError.SSL_UNTRUSTED;
      default -> SslError.SSL_INVALID;
    };
    SslCertificate none = new SslCertificate("", "", new Date(0), new Date(0));
    client.onReceivedSslError(view, new WebServices.Ssl(ok ->
        send("Security.handleCertificateError", "eventId", event, "action", ok ? "continue" : "cancel")),
        new SslError(kind, none, p.optString("requestURL")));
  }

  private void authenticate(JSONObject p) {
    JSONObject c = p.optJSONObject("authChallenge");
    String id = p.optString("requestId");
    HttpAuthHandler h = new WebServices.Auth((user, password) -> send("Fetch.continueWithAuth", "requestId", id,
        "authChallengeResponse", user == null ? json("response", "CancelAuth")
            : json("response", "ProvideCredentials", "username", user, "password", password)));
    if (c.optString("source").equals("Proxy")) h.cancel();  // the instance's proxy is not the app's business
    else client.onReceivedHttpAuthRequest(view, h, Uri.parse(c.optString("origin")).getHost(), c.optString("realm"));
  }

  private void download(JSONObject p) {
    String from = p.optString("url");
    JSONObject response = null;
    for (JSONObject r : responses.values()) if (r.optString("url").equals(from)) response = r;
    responses.values().remove(response);
    if (downloads == null) return;
    Map<String, String> headers = WebRequest.headers(response == null ? null : response.optJSONObject("headers"));
    String disposition = "", length = "-1";
    for (Map.Entry<String, String> h : headers.entrySet()) {
      if (h.getKey().equalsIgnoreCase("Content-Disposition")) disposition = h.getValue();
      if (h.getKey().equalsIgnoreCase("Content-Length")) length = h.getValue();
    }
    long size;
    try {
      size = Long.parseLong(length.trim());
    } catch (NumberFormatException e) {
      size = -1;
    }
    downloads.onDownloadStart(from, settings.getUserAgentString(), disposition,
        response == null ? "application/octet-stream" : response.optString("mimeType"), size);
  }

  // ---------------------------------------------------------------- scripts

  /** {@code loadUrl("javascript:...")}: a string it ends with becomes the page. */
  private void script(String percent) {
    String js;
    try {
      js = URLDecoder.decode(percent.replace("+", "%2B"), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      js = percent;
    }
    if (missing != null) return;
    ensureOpen();
    send("Runtime.evaluate", json("expression", js, "userGesture", true, "returnByValue", true), (r, error) -> {
      JSONObject v = r == null ? null : r.optJSONObject("result");
      if (v == null || !v.optString("type").equals("string") || r.has("exceptionDetails")) return;
      send("Runtime.evaluate", "expression",
          "document.open();document.write(" + JSONObject.quote(v.optString("value")) + ");document.close()");
    });
  }

  void evaluateJavascript(String js, ValueCallback<String> callback) {
    if (missing != null) {
      if (callback != null) WebViews.main(() -> callback.onReceiveValue("null"));
      return;
    }
    if (!settings.getJavaScriptEnabled()) Log.w(TAG, "evaluateJavascript while JavaScript is off");
    ensureOpen();
    // The value as JSON text, made there: an object's undefined, NaN and cycles are the engine's to judge.
    send("Runtime.evaluate", json("expression", js == null ? "" : js, "userGesture", true, "returnByValue", true), (r, error) -> {
      if (callback == null) return;
      JSONObject v = r == null || r.has("exceptionDetails") ? null : r.optJSONObject("result");
      Object value = v == null ? null : v.opt("value");
      String text = value == null || value == JSONObject.NULL ? "null"
          : value instanceof String s ? quote(s) : value instanceof Double d && d == Math.rint(d) && Math.abs(d) < 1e15
          ? Long.toString(d.longValue()) : value.toString();
      post(() -> callback.onReceiveValue(text));
    });
  }

  /** As Chromium writes a string: without {@code \/}, and with < escaped. */
  static String quote(String s) {
    return JSONObject.quote(s).replace("\\/", "/").replace("<", "\\u003C");
  }

  /** In our own world, or the page's: the value on the reading thread, or null. */
  void evaluate(String js, boolean own, Consumer<Object> done) {
    JSONObject p = json("expression", js, "returnByValue", true);
    Integer context = isolated;
    if (own && context != null) p = json("expression", js, "returnByValue", true, "contextId", context);
    evaluate(p, done);
  }

  private void evaluate(JSONObject p, Consumer<Object> done) {
    send("Runtime.evaluate", p, value(done));
  }

  private static WebEngine.Reply value(Consumer<Object> done) {
    return done == null ? null : (r, error) -> {
      JSONObject v = r == null ? null : r.optJSONObject("result");
      done.accept(v == null ? null : v.opt("value"));
    };
  }

  /** In our world of every frame. */
  void evaluateEverywhere(String js, Consumer<Object> done) {
    for (int w : worlds) evaluate(json("expression", js, "returnByValue", true, "contextId", w), done);
  }

  /** The same for a script that edits, in its turn among the keys and the text. */
  void inputEverywhere(String js, Consumer<Object> done) {
    input(SCRIPT, json("expression", js), value(done));
  }

  private void console(String method, JSONObject p) {
    String text, level, source = "";
    int line = 0;
    JSONArray objects = null;  // webconsole: the arguments whose contents follow the line
    if (method.equals("Log.entryAdded")) {
      JSONObject e = p.optJSONObject("entry");
      text = e.optString("text");
      level = e.optString("level");
      source = e.optString("url");
      line = e.optInt("lineNumber");
    } else if (method.equals("Runtime.exceptionThrown")) {
      JSONObject d = p.optJSONObject("exceptionDetails");
      JSONObject x = d.optJSONObject("exception");
      String what = x == null ? "" : x.optString("description", x.optString("value"));
      int end = what.indexOf('\n');
      text = d.optString("text") + (what.isEmpty() ? "" : " " + (end < 0 ? what : what.substring(0, end)));
      level = "error";
      if (x != null && WebViews.consoleObjects != 0) objects = new JSONArray().put(x);
      source = d.optString("url");
      line = d.optInt("lineNumber") + 1;
    } else {
      StringBuilder b = new StringBuilder();
      JSONArray args = p.optJSONArray("args");
      for (int i = 0; i < args.length(); i++) {
        JSONObject a = args.optJSONObject(i);
        if (i > 0) b.append(' ');
        b.append(a.has("value") ? a.optString("value") : a.optString("description", a.optString("type")));
      }
      text = b.toString();
      level = p.optString("type");
      int mode = WebViews.consoleObjects;
      if (mode == 2 || mode == 1 && (level.equals("error") || level.equals("warning") || level.equals("assert"))) objects = args;
      JSONObject stack = p.optJSONObject("stackTrace");
      JSONObject top = stack == null ? null : stack.optJSONArray("callFrames").optJSONObject(0);
      if (top != null) {
        source = top.optString("url");
        line = top.optInt("lineNumber") + 1;
      }
    }
    ConsoleMessage.MessageLevel l = switch (level) {
      case "error", "assert" -> ConsoleMessage.MessageLevel.ERROR;
      case "warning" -> ConsoleMessage.MessageLevel.WARNING;
      case "debug", "verbose" -> ConsoleMessage.MessageLevel.TIP;
      default -> ConsoleMessage.MessageLevel.LOG;
    };
    if (chrome == null || !chrome.onConsoleMessage(new ConsoleMessage(text, source, line, l)))
      Log.i("chromium", "[INFO:CONSOLE(" + line + ")] \"" + text + "\", source: " + source + " (" + line + ")");
    // After the line, which an app that takes it writes its own way or not at all: hence the line's number in ours.
    for (int i = 0; objects != null && i < objects.length(); i++) contents(line, i, objects.optJSONObject(i));
  }

  /**
   * As much of an object as JSON holds, cut at 8192 characters. Its getters and toJSON run, which an inspector's preview
   * does not do: the price of one line without an inspector.
   */
  private static final String CONTENTS_OF = "function(){var s;try{s=JSON.stringify(this);if(s===undefined)s=String(this)}"
      + "catch(e){s='not JSON: '+e}return String(s).slice(0,8192)}";

  /** {@code webconsole}: a line that says what argument {@code index} of the console line at {@code line} held. */
  private void contents(int line, int index, JSONObject argument) {
    String id = argument.optString("objectId");
    // An Error's own words are in the console line, and JSON has none of them.
    if (id.isEmpty() || argument.optString("subtype").equals("error")) return;
    String what = "console(" + line + ") argument " + index + ": ";
    send("Runtime.callFunctionOn", json("objectId", id, "functionDeclaration", CONTENTS_OF, "returnByValue", true),
        (r, error) -> {
          JSONObject v = r == null ? null : r.optJSONObject("result");
          Log.i("apksim", what + (v != null && v.has("value") ? v.optString("value") : "not read" + (error == null ? "" : ": " + error)));
        });
  }

  private void dialog(JSONObject p) {
    int type = switch (p.optString("type")) {
      case "alert" -> JsDialogHelper.ALERT;
      case "confirm" -> JsDialogHelper.CONFIRM;
      case "prompt" -> JsDialogHelper.PROMPT;
      default -> JsDialogHelper.UNLOAD;
    };
    JsPromptResult[] result = new JsPromptResult[1];
    result[0] = new JsPromptResult(r -> {
      JSONObject a = json("accept", result[0].getResult());
      String text = result[0].getStringResult();
      send("Page.handleJavaScriptDialog", text == null ? a : json("accept", result[0].getResult(), "promptText", text), null);
    });
    if (chrome == null) {
      result[0].cancel();
      return;
    }
    JsDialogHelper h = new JsDialogHelper(result[0], type, p.optString("defaultPrompt"), p.optString("message"), p.optString("url"));
    if (!h.invokeCallback(chrome, view)) h.showDialog(context());
  }

  // ---------------------------------------------------------------- windows a page opens

  private boolean windowAllowed(JSONObject p) {
    return p.optBoolean("userGesture") || settings.getJavaScriptCanOpenWindowsAutomatically();
  }

  private void popup(String target) {
    JSONObject w = windowOpen;
    windowOpen = null;
    if (w == null || SystemClock.uptimeMillis() - windowOpenAt > 5000 || !settings.supportMultipleWindows() || !windowAllowed(w)
        || chrome == null) {
      engine.discard(target);
      return;
    }
    WebView.WebViewTransport transport = view.new WebViewTransport();
    boolean[] answered = {false};
    Handler h = new Handler(Looper.getMainLooper(), m -> {
      if (answered[0]) return true;
      answered[0] = true;
      WebView to = transport.getWebView();
      WebPage p = to == null ? null : WebViewImpl.pageOf(to);
      if (p == null || p.opened) engine.discard(target);
      else p.adopt(target);
      return true;
    });
    Message m = h.obtainMessage(0, transport);
    if (!chrome.onCreateWindow(view, false, w.optBoolean("userGesture"), m) && !answered[0]) {
      answered[0] = true;
      engine.discard(target);
    }
  }

  /** The engine closed the page: a script's window.close. */
  @Override
  public void closed() {
    WebServices.Storage.INSTANCE.closed(this);  // the view may live on for long
    post(() -> {
      if (chrome != null) chrome.onCloseWindow(view);
    });
  }

  // ---------------------------------------------------------------- what the app asks

  String url() {
    return url;
  }

  String title() {
    return title;
  }

  int progress() {
    return progress;
  }

  List<Entry> entries() {
    return history;
  }

  int index() {
    return index;
  }

  boolean canGo(int steps) {
    int to = index + steps;
    return index >= 0 && to >= 0 && to < history.size();
  }

  void go(int steps) {
    if (!canGo(steps) || steps == 0) return;
    beforeLoad();
    int entry = goingTo = history.get(index + steps).id();
    navigate(() -> send("Page.navigateToHistoryEntry", "entryId", entry));
  }

  void clearHistory() {
    if (index < 0 || !opened) return;
    history = new ArrayList<>(List.of(history.get(index)));
    index = 0;
    send("Page.resetNavigationHistory");
  }
}
