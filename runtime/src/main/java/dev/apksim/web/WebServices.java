package dev.apksim.web;

import static dev.apksim.web.WebEngine.json;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.util.Log;
import android.webkit.GeolocationPermissions;
import android.webkit.HttpAuthHandler;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.ServiceWorkerWebSettings;
import android.webkit.SslErrorHandler;
import android.webkit.TracingConfig;
import android.webkit.TracingController;
import android.webkit.ValueCallback;
import android.webkit.WebBackForwardList;
import android.webkit.WebChromeClient;
import android.webkit.WebHistoryItem;
import android.webkit.WebIconDatabase;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import dev.apksim.WebViews;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** The small objects that WebView's callers hold: handlers of a question, the history, the process-wide services. */
final class WebServices {
  private WebServices() {}

  static final class Gone extends RenderProcessGoneDetail {
    public Object $$robo$getData() {
      return WebShadows.data(RenderProcessGoneDetail.class, this);
    }

    private final boolean crashed;

    Gone(boolean crashed) {
      this.crashed = crashed;
    }

    @Override
    public boolean didCrash() {
      return crashed;
    }

    @Override
    public int rendererPriorityAtExit() {
      return android.webkit.WebView.RENDERER_PRIORITY_IMPORTANT;
    }
  }

  static final class Ssl extends SslErrorHandler {
    private Consumer<Boolean> answer;

    Ssl(Consumer<Boolean> answer) {
      this.answer = answer;
    }

    private synchronized void say(boolean ok) {
      Consumer<Boolean> a = answer;
      answer = null;
      if (a != null) a.accept(ok);
    }

    @Override
    public void proceed() {
      say(true);
    }

    @Override
    public void cancel() {
      say(false);
    }
  }

  static final class Auth extends HttpAuthHandler {
    private BiConsumer<String, String> answer;

    Auth(BiConsumer<String, String> answer) {
      this.answer = answer;
    }

    private synchronized void say(String user, String password) {
      BiConsumer<String, String> a = answer;
      answer = null;
      if (a != null) a.accept(user, password);
    }

    @Override
    public boolean useHttpAuthUsernamePassword() {
      return false;
    }

    @Override
    public void proceed(String user, String password) {
      say(user == null ? "" : user, password == null ? "" : password);
    }

    @Override
    public void cancel() {
      say(null, null);
    }
  }

  // ---------------------------------------------------------------- history

  static final class Item extends WebHistoryItem {
    public Object $$robo$getData() {
      return WebShadows.data(WebHistoryItem.class, this);
    }

    private final WebPage.Entry e;

    Item(WebPage.Entry e) {
      this.e = e;
    }

    @Override
    public int getId() {
      return e.id();
    }

    @Override
    public String getUrl() {
      return e.url();
    }

    @Override
    public String getOriginalUrl() {
      return e.original();
    }

    @Override
    public String getTitle() {
      return e.title();
    }

    @Override
    public android.graphics.Bitmap getFavicon() {
      return null;
    }

    @Override
    protected WebHistoryItem clone() {
      return new Item(e);
    }
  }

  static final class History extends WebBackForwardList {
    public Object $$robo$getData() {
      return WebShadows.data(WebBackForwardList.class, this);
    }

    private final List<WebPage.Entry> all;
    private final int index;

    History(List<WebPage.Entry> all, int index) {
      this.all = List.copyOf(all);
      this.index = all.isEmpty() ? -1 : index;
    }

    @Override
    public WebHistoryItem getCurrentItem() {
      return getItemAtIndex(index);
    }

    @Override
    public int getCurrentIndex() {
      return index;
    }

    @Override
    public WebHistoryItem getItemAtIndex(int i) {
      return i < 0 || i >= all.size() ? null : new Item(all.get(i));
    }

    @Override
    public int getSize() {
      return all.size();
    }

    @Override
    protected WebBackForwardList clone() {
      return new History(all, index);
    }
  }

  // ---------------------------------------------------------------- a page's lists and files

  static void choose(WebPage page, JSONObject said) {
    JSONArray options = said.optJSONArray("l");
    CharSequence[] labels = new CharSequence[options.length()];
    for (int i = 0; i < labels.length; i++) labels[i] = options.optJSONArray(i).optString(0);
    String frame = said.optString("i");
    try {
      new AlertDialog.Builder(page.context()).setSingleChoiceItems(labels, said.optInt("x"), (d, i) -> {
        if (options.optJSONArray(i).optBoolean(1)) return;
        page.evaluateEverywhere("apksimPick(" + JSONObject.quote(frame) + "," + i + ")", null);
        d.dismiss();
      }).show();
    } catch (RuntimeException e) {
      Log.w("WebView", "a list needs an Activity's context to open: " + e.getMessage());
    }
  }

  private static final class Params extends WebChromeClient.FileChooserParams {
    public Object $$robo$getData() {
      return WebShadows.data(WebChromeClient.FileChooserParams.class, this);
    }

    private final int mode;
    private final String[] types;
    private final boolean capture;

    Params(int mode, String[] types, boolean capture) {
      this.mode = mode;
      this.types = types;
      this.capture = capture;
    }

    @Override
    public int getMode() {
      return mode;
    }

    @Override
    public String[] getAcceptTypes() {
      return types;
    }

    @Override
    public boolean isCaptureEnabled() {
      return capture;
    }

    @Override
    public CharSequence getTitle() {
      return null;
    }

    @Override
    public String getFilenameHint() {
      return null;
    }

    @Override
    public Intent createIntent() {
      Intent i = new Intent(Intent.ACTION_GET_CONTENT);
      i.addCategory(Intent.CATEGORY_OPENABLE);
      i.setType(types.length > 0 && types[0].contains("/") ? types[0] : "*/*");
      if (mode == MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
      return i;
    }
  }

  /** An input for files was tapped: the app's chooser, and its files' contents into the page. */
  static void chooseFiles(WebPage page, JSONObject p) {
    int node = p.optInt("backendNodeId");
    page.send("DOM.resolveNode", json("backendNodeId", node, "objectGroup", "apksim"), (r, error) -> {
      String object = r == null ? null : r.optJSONObject("object").optString("objectId");
      if (object == null) return;
      page.send("Runtime.callFunctionOn", json("objectId", object, "returnByValue", true, "functionDeclaration",
          "function(){return [this.accept,this.hasAttribute('capture'),this.webkitdirectory]}"), (a, e) -> {
        JSONArray v = a == null ? null : a.optJSONObject("result").optJSONArray("value");
        if (v == null) return;
        List<String> types = new ArrayList<>();
        for (String t : v.optString(0).split(",")) if (!t.isBlank()) types.add(t.trim());
        int mode = v.optBoolean(2) ? WebChromeClient.FileChooserParams.MODE_OPEN_FOLDER
            : p.optString("mode").equals("selectMultiple") ? WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
            : WebChromeClient.FileChooserParams.MODE_OPEN;
        page.post(() -> {
          if (page.chrome == null) return;
          boolean[] once = {false};
          page.chrome.onShowFileChooser(page.view, uris -> {
            if (once[0]) throw new IllegalStateException("showFileChooser result was already called");
            once[0] = true;
            if (uris != null && uris.length > 0) WebEngine.POOL.execute(() -> files(page, object, uris));
          }, new Params(mode, types.toArray(new String[0]), v.optBoolean(1)));
        });
      });
    });
  }

  private static void files(WebPage page, String object, Uri[] uris) {
    JSONArray args = new JSONArray();
    for (Uri u : uris) {
      if (u == null) continue;
      try (InputStream in = page.context().getContentResolver().openInputStream(u)) {
        String name = u.getLastPathSegment(), type = page.context().getContentResolver().getType(u);
        try (android.database.Cursor c = "content".equals(u.getScheme()) ? page.context().getContentResolver()
            .query(u, new String[] {android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null) : null) {
          if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
        }
        if (type == null && name != null) {
          type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1));
        }
        args.put(json("value", new JSONArray().put(name == null ? "file" : name).put(type == null ? "" : type)
            .put(Base64.getEncoder().encodeToString(in.readAllBytes())).toString()));
      } catch (IOException | RuntimeException e) {
        Log.w("WebView", "a chosen file cannot be read: " + e.getClass().getSimpleName());
      }
    }
    page.send("Runtime.callFunctionOn", "objectId", object, "arguments", args, "functionDeclaration", """
        function(...files) {
          const t = new DataTransfer();
          for (const f of files) {
            const [name, type, data] = JSON.parse(f);
            t.items.add(new File([Uint8Array.from(atob(data), c => c.charCodeAt(0))], name, {type}));
          }
          this.files = t.files;
          for (const e of ['input', 'change']) this.dispatchEvent(new Event(e, {bubbles: true}));
        }""");
  }

  static final class Print extends PrintDocumentAdapter {
    public Object $$robo$getData() {
      return WebShadows.data(PrintDocumentAdapter.class, this);
    }

    private final WebPage page;
    private final String name;
    private PrintAttributes attributes;

    Print(WebPage page, String name) {
      this.page = page;
      this.name = name;
    }

    @Override
    public void onLayout(PrintAttributes old, PrintAttributes now, CancellationSignal cancel, LayoutResultCallback callback,
        android.os.Bundle extras) {
      attributes = now;
      callback.onLayoutFinished(new PrintDocumentInfo.Builder(name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
          .build(), !now.equals(old));
    }

    @Override
    public void onWrite(PageRange[] pages, ParcelFileDescriptor to, CancellationSignal cancel, WriteResultCallback callback) {
      JSONObject o = json("printBackground", true);
      PrintAttributes.MediaSize size = attributes == null ? null : attributes.getMediaSize();
      if (size != null) o = json("printBackground", true, "paperWidth", size.getWidthMils() / 1000.0, "paperHeight", size.getHeightMils() / 1000.0);
      page.send("Page.printToPDF", o, (r, error) -> {
        if (r == null) {
          page.post(() -> callback.onWriteFailed(error));
          return;
        }
        try (OutputStream out = new FileOutputStream(to.getFileDescriptor())) {
          out.write(Base64.getDecoder().decode(r.optString("data")));
          page.post(() -> callback.onWriteFinished(new PageRange[] {PageRange.ALL_PAGES}));
        } catch (IOException e) {
          page.post(() -> callback.onWriteFailed(e.getMessage()));
        }
      });
    }
  }

  // ---------------------------------------------------------------- what pages stored

  /**
   * WebStorage, and the promise that an app whose data was cleared finds its pages' data gone. The engine clears storage
   * only by its key (a site's own is its origin and a slash; a frame's in another site's page names both), and only
   * through a page: the keys are kept beside the slot. What is to go is so until the engine has said that it went, and
   * with no page to say it to, the next one is told before it loads anything.
   */
  static final class Storage extends WebStorage {
    static final Storage INSTANCE = new Storage();
    private static final String TYPES = "local_storage,indexeddb,cache_storage,service_workers,file_systems,websql";
    /** In {@link #doomed}, for what the engine kept of the pages' files. No key is spelled so. */
    private static final String CACHE = "cache";
    // Guarded by this, as is the rest. A line of the file is a key, or a key (or CACHE) to clear after a "-".
    private Set<String> keys;
    private final Set<String> doomed = new TreeSet<>();
    private final Map<String, Command> clearing = new HashMap<>();
    /** The pages, each with the keys of what it shows: that may store more at any time. */
    private final Map<WebPage, Set<String>> live = new LinkedHashMap<>();

    private static Path file() {
      Path d = WebViews.deviceDir();
      return d == null ? null : d.resolve("webview-storage");
    }

    private Set<String> keys() {
      if (keys != null) return keys;
      keys = new TreeSet<>();
      try {
        Path f = file();
        if (f != null && Files.exists(f)) {
          for (String l : Files.readAllLines(f)) {
            if (l.startsWith("-")) doomed.add(l.substring(1));
            else keys.add(l);
          }
        }
        // The app's folder has this one while the app has its data.
        Path data = WebViews.dataDir();
        Path mark = data == null ? null : data.resolve("app_webview").resolve("apksim");
        if (mark != null && !Files.exists(mark)) {
          doom(List.copyOf(keys));
          doom(List.of(CACHE));
          Files.createDirectories(mark.getParent());
          Files.createFile(mark);
        }
      } catch (IOException e) {
        Log.w("WebView", "the list of sites with data: " + e);
      }
      return keys;
    }

    private void write() {
      try {
        Path f = file();
        if (f == null) return;
        List<String> lines = new ArrayList<>(keys);
        for (String k : doomed) lines.add("-" + k);
        Files.write(f, lines);
      } catch (IOException e) {
        Log.w("WebView", "the list of sites with data: " + e);
      }
    }

    /** PAGE is ready for commands, and has loaded nothing. Any thread. */
    synchronized void opened(WebPage page) {
      if (page.destroyed()) return;
      live.put(page, new HashSet<>());
      keys();
      clear();
    }

    /** PAGE takes no more commands, and may have left some without an answer, or with an error for one. Any thread. */
    synchronized void closed(WebPage page) {
      if (live.remove(page) == null) return;
      clearing.values().removeIf(c -> c.by == page);
      clear();
    }

    /** PAGE shows a document whose storage has KEY: another one (TOP), or a frame's in the one it has. Any thread. */
    synchronized void visited(WebPage page, String key, boolean top) {
      Set<String> shown = live.get(page);
      if (shown != null && top) shown.clear();
      if (!key.startsWith("http")) return;
      if (shown != null) shown.add(key);
      if (keys().add(key)) write();
    }

    /** The key of the site of URL, or "". A name and a password in the address are not for the file. */
    static String key(String url) {
      Uri u = Uri.parse(url);
      String at = u.getAuthority();
      return u.getScheme() == null || at == null ? "" : u.getScheme() + "://" + at.substring(at.lastIndexOf('@') + 1) + "/";
    }

    private void doom(Collection<String> some) {
      doomed.addAll(some);
      for (String k : some) {  // one that is visited later is on the list again
        if (live.values().stream().noneMatch(shown -> shown.contains(k))) keys.remove(k);
      }
      some.forEach(clearing::remove);  // and may have stored more since the last command
      write();
    }

    private void clear() {
      if (live.isEmpty()) return;
      WebPage page = live.keySet().iterator().next();
      for (String k : List.copyOf(doomed)) {
        Command c = new Command(page);
        if (clearing.putIfAbsent(k, c) != null) continue;
        WebEngine.Reply done = (r, error) -> cleared(k, c, error);
        if (k.equals(CACHE)) page.send("Network.clearBrowserCache", null, done);
        else page.send("Storage.clearDataForStorageKey", json("storageKey", k, "storageTypes", TYPES), done);
      }
    }

    /** One time that a page was told to clear a key: the answer to an earlier one says nothing of a later one. */
    private static final class Command {
      final WebPage by;

      Command(WebPage by) {
        this.by = by;
      }
    }

    private synchronized void cleared(String key, Command of, String error) {
      if (!clearing.remove(key, of)) return;  // told again meanwhile, this page or another
      if (error != null) {
        Log.w("WebView", "a site's data is not cleared yet: " + error);  // the next page tries again
      } else if (doomed.remove(key)) {
        write();
      }
    }

    /** WebView.clearCache. The engine has no way to clear only what is in memory. */
    synchronized void clearCache() {
      keys();
      doom(List.of(CACHE));
      clear();
    }

    @Override
    public synchronized void deleteAllData() {
      doom(List.copyOf(keys()));
      clear();
    }

    @Override
    public synchronized void deleteOrigin(String origin) {
      if (origin == null || !origin.startsWith("http")) return;
      String site = key(origin);
      Set<String> all = new TreeSet<>(Set.of(site));  // and what its frames keep in other sites' pages
      for (String k : keys()) if (k.startsWith(site + "^")) all.add(k);
      doom(all);
      clear();
    }

    /** The engine does not tell how much a site holds: the sites, with nothing said of their size. */
    @Override
    @SuppressWarnings("rawtypes")
    public synchronized void getOrigins(ValueCallback<Map> callback) {
      Map<String, Origin> all = new HashMap<>();
      for (String k : keys()) {
        if (k.indexOf('^') >= 0) continue;  // a frame's in another site's page
        String o = k.substring(0, k.length() - 1);
        all.put(o, new Named(o));
      }
      WebViews.main(() -> callback.onReceiveValue(all));
    }

    private static final class Named extends Origin {
      Named(String origin) {
        super(origin, 0, 0);
      }
    }

    @Override
    public void getUsageForOrigin(String origin, ValueCallback<Long> callback) {
      WebViews.main(() -> callback.onReceiveValue(0L));
    }

    @Override
    public void getQuotaForOrigin(String origin, ValueCallback<Long> callback) {
      WebViews.main(() -> callback.onReceiveValue(0L));
    }

    @Override
    public void setQuotaForOrigin(String origin, long quota) {}
  }

  /** The app's answers to sites that ask where the device is. No page is given a location here. */
  static final class Geolocation extends GeolocationPermissions {
    static final Geolocation INSTANCE = new Geolocation();
    private final Set<String> allowed = new HashSet<>();

    @Override
    public synchronized void getOrigins(ValueCallback<Set<String>> callback) {
      Set<String> all = new HashSet<>(allowed);
      WebViews.main(() -> callback.onReceiveValue(all));
    }

    @Override
    public synchronized void getAllowed(String origin, ValueCallback<Boolean> callback) {
      boolean yes = allowed.contains(origin);
      WebViews.main(() -> callback.onReceiveValue(yes));
    }

    @Override
    public synchronized void clear(String origin) {
      allowed.remove(origin);
    }

    @Override
    public synchronized void allow(String origin) {
      allowed.add(origin);
    }

    @Override
    public synchronized void clearAll() {
      allowed.clear();
    }
  }

  static final class Workers extends ServiceWorkerController {
    public Object $$robo$getData() {
      return WebShadows.data(ServiceWorkerController.class, this);
    }

    static final Workers INSTANCE = new Workers();
    private final ServiceWorkerWebSettings settings = new WorkerSettings();

    @Override
    public ServiceWorkerWebSettings getServiceWorkerWebSettings() {
      return settings;
    }

    @Override
    public void setServiceWorkerClient(ServiceWorkerClient client) {
      if (client != null) Log.w("WebView", "apksim: the requests of service workers do not reach a ServiceWorkerClient");
    }
  }

  private static final class WorkerSettings extends ServiceWorkerWebSettings {
    public Object $$robo$getData() {
      return WebShadows.data(ServiceWorkerWebSettings.class, this);
    }

    private int cacheMode = WebSettings.LOAD_DEFAULT;
    private boolean content = true, file, block;

    @Override
    public void setCacheMode(int mode) {
      cacheMode = mode;
    }

    @Override
    public int getCacheMode() {
      return cacheMode;
    }

    @Override
    public void setAllowContentAccess(boolean on) {
      content = on;
    }

    @Override
    public boolean getAllowContentAccess() {
      return content;
    }

    @Override
    public void setAllowFileAccess(boolean on) {
      file = on;
    }

    @Override
    public boolean getAllowFileAccess() {
      return file;
    }

    @Override
    public void setBlockNetworkLoads(boolean on) {
      block = on;
    }

    @Override
    public boolean getBlockNetworkLoads() {
      return block;
    }
  }

  static final class Tracing extends TracingController {
    public Object $$robo$getData() {
      return WebShadows.data(TracingController.class, this);
    }

    static final Tracing INSTANCE = new Tracing();

    @Override
    public void start(TracingConfig config) {}

    @Override
    public boolean stop(OutputStream out, Executor executor) {
      return false;
    }

    @Override
    public boolean isTracing() {
      return false;
    }
  }

  @SuppressWarnings("deprecation")
  static final class Icons extends WebIconDatabase {
    public Object $$robo$getData() {
      return WebShadows.data(WebIconDatabase.class, this);
    }

    static final Icons INSTANCE = new Icons();

    @Override
    public void open(String path) {}

    @Override
    public void close() {}

    @Override
    public void removeAllIcons() {}

    @Override
    public void requestIconForPageUrl(String url, IconListener listener) {}

    @Override
    public void bulkRequestIconForPageUrl(android.content.ContentResolver r, String where, IconListener listener) {}

    @Override
    public void retainIconForPageUrl(String url) {}

    @Override
    public void releaseIconForPageUrl(String url) {}
  }
}
