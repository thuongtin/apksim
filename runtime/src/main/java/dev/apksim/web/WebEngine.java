package dev.apksim.web;

import android.content.res.Resources;
import dev.apksim.WebViews;
import dev.apksim.webview.PageScripts;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The slot's one browser engine, shared by the app's WebViews, and the DevTools protocol spoken to it over a pipe
 * (docs/internals/browser.md "WebView"). Started by the first page that needs it. {@code send} never blocks: one thread
 * starts the engine and writes, one reads. Replies and events come on the reading thread, which must not wait for the
 * main thread (that one waits for it in {@link #call}).
 */
final class WebEngine {
  /** The answer to a command: RESULT, or null and why not. */
  interface Reply {
    void done(JSONObject result, String error);
  }

  /** A page. Everything on the reading thread. */
  interface Target {
    void attached(String targetId, String session);

    void event(String method, JSONObject params);

    /** A drawing of the page: its image's file format, and the event without it. */
    void frame(byte[] image, JSONObject params);

    /** The page was closed, but not by {@link #close}: its script did. */
    void closed();

    /** The engine is not there, or not any more. */
    void gone(String reason, boolean crashed);
  }

  private static final byte[] FRAME = "{\"method\":\"Page.screencastFrame\"".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] DATA = "\"data\":\"".getBytes(StandardCharsets.US_ASCII);

  private static WebEngine current;
  private static final AtomicInteger threads = new AtomicInteger();

  /** For what may take long, such as the app's own shouldInterceptRequest: never the reading thread, nor the main one. */
  static final ExecutorService POOL = Executors.newFixedThreadPool(4, r -> daemon(r, "apksim-webview-" + threads.incrementAndGet()));

  private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> daemon(r, "apksim-webview-out"));
  private final ScheduledExecutorService later = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "apksim-webview-cookies"));
  private final AtomicInteger lastId = new AtomicInteger();
  private final Map<Integer, Reply> pending = new ConcurrentHashMap<>();
  private final Map<String, Target> sessions = new ConcurrentHashMap<>();
  /** Guarded by itself: pages by target, and sessions that came before their page said which target it is. */
  private final Map<String, Target> targets = new HashMap<>();
  private final Map<String, String> early = new HashMap<>();
  /** Why there can be no engine, known before any is started; or null. About 10 ms, once a run. */
  final String unavailable = WebViews.unavailableReason();
  private final int processors = WebViews.processors();
  final long memoryKb = WebViews.memoryKb();
  /** The processors are not in it: the engine has an override for those. */
  private final String device = PageScripts.device(0, memoryKb, WebViews.platform());
  private Process process;
  private OutputStream out;
  /** The writing thread, which has nothing to wait for behind itself. */
  private volatile Thread starting;
  private volatile boolean ready;
  private volatile String gone;
  private volatile boolean closing;
  private boolean saving;

  private static Thread daemon(Runnable r, String name) {
    Thread t = new Thread(r, name);
    t.setDaemon(true);
    return t;
  }

  static synchronized WebEngine get() {
    if (current == null || current.gone != null) {
      current = new WebEngine();
      current.writer.execute(current::start);
    }
    return current;
  }

  /** The engine if one was started and has not ended. */
  static synchronized WebEngine running() {
    return current == null || current.gone != null ? null : current;
  }

  /** Between tests: nothing is kept. */
  static synchronized void reset() {
    WebEngine e = current;
    current = null;
    WebViews.atExit = null;
    if (e != null) {
      e.closing = true;
      e.fail("the test ended", false);
      if (e.process != null) e.process.destroyForcibly();
    }
  }

  // ---------------------------------------------------------------- starting and ending

  private void start() {
    starting = Thread.currentThread();
    String why = unavailable;
    if (why == null) {
      try {
        Process p = WebViews.start(Resources.getSystem().getDisplayMetrics().density);
        process = p;
        out = p.getOutputStream();
        Thread reader = daemon(() -> read(p), "apksim-webview-in");
        reader.start();
        WebViews.atExit = this::close;
        CompletableFuture<String> answer = new CompletableFuture<>();
        write(null, "Browser.getVersion", null, (r, e) -> answer.complete(e));
        String e = answer.get(30, TimeUnit.SECONDS);
        if (e != null) {
          why = e;
          reader.join(2000);  // it knows more, when the helper said why there is no engine
        }
      } catch (IOException e) {
        why = "it cannot start: " + e.getMessage();
      } catch (Exception e) {
        why = "it did not answer in 30 seconds";
      }
    }
    if (why != null) {
      fail(why, false);
      if (process != null) process.destroy();  // slow or not, nobody speaks to it any more
      return;
    }
    // What the app keeps is the truth between runs: the engine's own file lags behind it, and `clear data` empties it.
    WebCookies.fill(this);
    write(null, "Browser.setDownloadBehavior", json("behavior", "deny", "eventsEnabled", true), null);
    write(null, "Target.setAutoAttach", attach("page", "shared_worker", "service_worker"), null);
    ready = true;
  }

  /** On the writing thread: the command, and what follows it only after its answer. */
  JSONObject writeAndWait(String method, JSONObject params) {
    CompletableFuture<JSONObject> f = new CompletableFuture<>();
    write(null, method, params, (r, e) -> f.complete(r));
    try {
      return f.get(10, TimeUnit.SECONDS);
    } catch (Exception e) {
      return null;
    }
  }

  /** At the app's end: the page's cookies into the app's file, then the engine's own way out, which writes its storage. */
  private void close() {
    if (gone != null) return;
    closing = true;
    if (ready) {
      WebCookies.save();
      send(null, "Browser.close", null, null);
    }
    try {
      if (process != null && !process.waitFor(ready ? 2000 : 0, TimeUnit.MILLISECONDS)) process.destroy();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void fail(String why, boolean crashed) {
    synchronized (this) {
      if (gone != null) return;
      gone = why;
    }
    for (Integer id : new ArrayList<>(pending.keySet())) {
      Reply r = pending.remove(id);
      if (r != null) r.done(null, why);
    }
    List<Target> all;
    synchronized (targets) {
      all = new ArrayList<>(targets.values());
    }
    for (Target t : all) t.gone(why, crashed);
    writer.shutdown();
    later.shutdownNow();
  }

  boolean ended() {
    return gone != null;
  }

  // ---------------------------------------------------------------- commands

  /** Sends METHOD to a page's SESSION, or to the browser (null). Any thread; in the order of the calls. */
  void send(String session, String method, JSONObject params, Reply reply) {
    try {
      writer.execute(() -> write(session, method, params, reply));
    } catch (java.util.concurrent.RejectedExecutionException e) {
      if (reply != null) reply.done(null, gone);
    }
  }

  /** Runs what waits for its answers ({@link #writeAndWait}), with nothing sent after it before: what the next page's load must find done. */
  void inOrder(Runnable commands) {
    if (Thread.currentThread() == starting) {
      commands.run();
      return;
    }
    try {
      writer.execute(commands);
    } catch (java.util.concurrent.RejectedExecutionException e) {
      // ended: the next engine is filled anew
    }
  }

  private void write(String session, String method, JSONObject params, Reply reply) {
    int id = lastId.incrementAndGet();
    if (reply != null) pending.put(id, reply);
    try {
      JSONObject o = new JSONObject().put("id", id).put("method", method);
      if (params != null) o.put("params", params);
      if (session != null) o.put("sessionId", session);
      if (gone != null || out == null) throw new IOException(gone);
      byte[] b = o.toString().getBytes(StandardCharsets.UTF_8);
      out.write(Arrays.copyOf(b, b.length + 1));
      out.flush();
    } catch (IOException | JSONException e) {
      Reply r = pending.remove(id);
      if (r != null) r.done(null, gone != null ? gone : "the engine ended");
    }
  }

  /** Waits for the answer: null when there is none in MS, an error, or no engine yet. Not on the reading thread. */
  JSONObject call(String session, String method, JSONObject params, long ms) {
    if (!ready || gone != null) return null;
    CompletableFuture<JSONObject> f = new CompletableFuture<>();
    send(session, method, params, (r, e) -> f.complete(r));
    try {
      return f.get(ms, TimeUnit.MILLISECONDS);
    } catch (Exception e) {
      return null;
    }
  }

  /** Something was answered by the network: cookies may have changed. The app's file has them a second later. */
  void cookiesMayHaveChanged() {
    synchronized (later) {
      if (saving || gone != null) return;
      saving = true;
    }
    try {
      later.schedule(() -> {
        synchronized (later) {
          saving = false;
        }
        WebCookies.save();
      }, 1, TimeUnit.SECONDS);
    } catch (java.util.concurrent.RejectedExecutionException e) {
      // ended
    }
  }

  // ---------------------------------------------------------------- pages

  /** A new page for TARGET, which hears {@code attached} and then its events. */
  void open(Target target) {
    synchronized (targets) {
      targets.put("new:" + System.identityHashCode(target), target);  // hears `gone` meanwhile
    }
    if (gone != null) {
      target.gone(gone, false);
      return;
    }
    send(null, "Target.createTarget", json("url", "about:blank"), (r, e) -> {
      if (r == null) return;
      boolean wanted;
      synchronized (targets) {
        wanted = targets.containsKey("new:" + System.identityHashCode(target));
      }
      if (wanted) adopt(r.optString("targetId"), target);
      else discard(r.optString("targetId"));
    });
  }

  /** TARGET is the page with that id, which a page opened or {@link #open} asked for. */
  void adopt(String targetId, Target target) {
    String session;
    synchronized (targets) {
      targets.remove("new:" + System.identityHashCode(target));
      targets.put(targetId, target);
      session = early.remove(targetId);
      if (session != null) sessions.put(session, target);
    }
    if (session != null) target.attached(targetId, session);
  }

  void close(String targetId, Target target) {
    synchronized (targets) {
      targets.remove("new:" + System.identityHashCode(target));
      if (targetId != null) targets.remove(targetId);
    }
    if (targetId != null) discard(targetId);
  }

  /** Closes a page that has no TARGET: one that a page opened and the app does not want. */
  void discard(String targetId) {
    synchronized (targets) {
      early.remove(targetId);
    }
    send(null, "Target.closeTarget", json("targetId", targetId), null);
  }

  // ---------------------------------------------------------------- reading

  private void read(Process p) {
    String why = null;
    try (InputStream in = p.getInputStream()) {
      byte[] buf = new byte[1 << 16];
      ByteArrayOutputStream part = new ByteArrayOutputStream(1 << 16);
      for (int n; (n = in.read(buf)) >= 0; ) {
        int from = 0;
        for (int i = 0; i < n; i++) {
          if (buf[i] != 0) continue;
          part.write(buf, from, i - from);
          from = i + 1;
          byte[] message = part.toByteArray();
          part = message.length > 1 << 20 ? new ByteArrayOutputStream(1 << 16) : part;
          part.reset();
          try {
            String failed = message(message);
            if (failed != null) why = failed;
          } catch (JSONException | RuntimeException e) {
            System.err.println("[apksim] WebView: a message of the engine was not understood: " + e);
          }
        }
        part.write(buf, from, n - from);
      }
      String last = part.toString(StandardCharsets.UTF_8).trim();  // the helper's own lines end with no zero
      for (String l : last.isEmpty() ? new String[0] : last.split("\n")) {
        String failed = message(l.getBytes(StandardCharsets.UTF_8));
        if (failed != null) why = failed;
      }
    } catch (IOException | JSONException e) {
      // destroyed
    }
    fail(why != null ? why : "it ended", why == null && !closing);
  }

  /** The helper's own word, when it could not start the engine. */
  private String message(byte[] m) throws JSONException {
    if (startsWith(m, 0, FRAME)) {
      int from = indexOf(m, DATA, FRAME.length) + DATA.length;
      int to = from;
      while (m[to] != '"') to++;
      ByteArrayOutputStream rest = new ByteArrayOutputStream(1024);
      rest.write(m, 0, from);
      rest.write(m, to, m.length - to);
      JSONObject o = new JSONObject(rest.toString(StandardCharsets.UTF_8));
      Target t = sessions.get(o.optString("sessionId"));
      if (t != null) {
        ByteBuffer image = java.util.Base64.getDecoder().decode(ByteBuffer.wrap(m, from, to - from));
        t.frame(image.remaining() == image.array().length ? image.array() : Arrays.copyOf(image.array(), image.remaining()),
            o.getJSONObject("params"));
      }
      return null;
    }
    String text = new String(m, StandardCharsets.UTF_8);
    JSONObject o = new JSONObject(text);
    if (o.has("ev")) return o.optString("why");
    if (o.has("id")) {
      Reply r = pending.remove(o.getInt("id"));
      if (r != null) {
        JSONObject error = o.optJSONObject("error");
        r.done(error == null ? o.optJSONObject("result") : null, error == null ? null : error.optString("message"));
      }
      return null;
    }
    JSONObject params = o.optJSONObject("params");
    if (params == null) params = new JSONObject();
    String method = o.optString("method");
    if (method.equals("Target.attachedToTarget")) {
      attached(params);
    } else if (method.equals("Target.detachedFromTarget")) {
      Target t = sessions.remove(params.optString("sessionId"));
      boolean ours;
      synchronized (targets) {
        ours = t != null && targets.values().remove(t);
      }
      if (ours) t.closed();
    } else if (method.equals("Inspector.targetReloadedAfterCrash") && !sessions.containsKey(o.optString("sessionId"))) {
      worker(o.optString("sessionId"));  // a service worker that was stopped or died runs again, held as the first time
    } else {
      Target t = sessions.get(o.optString("sessionId"));
      if (t != null) t.event(method, params);
    }
    return null;
  }

  /** Sessions of their own for new targets of these TYPES, none of which runs a script before it is told to. */
  private static JSONObject attach(String... types) {
    JSONArray filter = new JSONArray();
    for (String t : types) filter.put(json("type", t));
    return json("autoAttach", true, "waitForDebuggerOnStart", true, "flatten", true, "filter", filter);
  }

  /**
   * What the scripts of a page (its frames too) or of a worker are told of the device, before their first line: the
   * engine has it from each session alone, and so each hears of the workers it starts ({@link #attached}).
   */
  void device(String session, boolean page) {
    // The protocol sets neither the platform of a worker nor the memory: a script does, before any of the page's.
    if (page) send(session, "Page.addScriptToEvaluateOnNewDocument", json("source", device, "runImmediately", true), null);
    else send(session, "Runtime.evaluate", json("expression", device), null);
    if (processors > 0) send(session, "Emulation.setHardwareConcurrencyOverride", json("hardwareConcurrency", processors), null);
    send(session, "Target.setAutoAttach", attach("worker"), null);
  }

  /** Lets a held worker go, told of the device. */
  private void worker(String session) {
    device(session, false);
    send(session, "Runtime.runIfWaitingForDebugger", null, null);
  }

  private void attached(JSONObject params) {
    JSONObject info = params.optJSONObject("targetInfo");
    if (!info.optString("type").equals("page")) {
      worker(params.optString("sessionId"));
      return;
    }
    String id = info.optString("targetId"), session = params.optString("sessionId"), opener = info.optString("openerId");
    Target t, by;
    synchronized (targets) {
      t = targets.get(id);
      by = targets.get(opener);
      if (t == null) early.put(id, session);
      else sessions.put(session, t);
    }
    if (t != null) t.attached(id, session);
    else if (by != null) by.event("apksim.popup", info);
  }

  private static boolean startsWith(byte[] m, int at, byte[] what) {
    return m.length - at >= what.length && Arrays.equals(m, at, at + what.length, what, 0, what.length);
  }

  private static int indexOf(byte[] m, byte[] what, int from) {
    for (int i = from; i <= m.length - what.length; i++) if (m[i] == what[0] && startsWith(m, i, what)) return i;
    throw new IllegalArgumentException("no " + new String(what, StandardCharsets.US_ASCII));
  }

  /** {@code json("name", value, ...)}. */
  static JSONObject json(Object... pairs) {
    try {
      JSONObject o = new JSONObject();
      for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
      return o;
    } catch (JSONException e) {
      throw new IllegalArgumentException(e);
    }
  }
}
