package dev.apksim.web;

import static dev.apksim.web.WebEngine.json;

import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.webkit.JavascriptInterface;
import dev.apksim.WebViews;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * addJavascriptInterface: a page's call into the app, which returns the app's answer. The page's side sends the call
 * through a binding and then waits in {@code prompt}, which only the answer ends: the protocol has no other call that
 * a script waits for. The page's scripts can reach neither, nor tell them from outside: both are taken before the
 * page's first script runs, and the prompt is known by a secret. Methods run on a thread called JavaBridge, as on a
 * device (docs/internals/browser.md "WebView").
 */
final class WebBridge {
  private static Handler thread;

  private final WebPage page;
  private final String binding = "b" + UUID.randomUUID().toString().replace("-", "");
  private final String secret = UUID.randomUUID().toString();
  private final Map<String, Integer> names = new LinkedHashMap<>();
  private final Map<Integer, Object> objects = new ConcurrentHashMap<>();
  private final AtomicInteger lastId = new AtomicInteger();
  /** Guarded by itself, as is the next: answers whose prompt has not come, and may not: a beforeunload has none. */
  private final Map<String, String> answers = new LinkedHashMap<>() {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, String> e) {
      return size() > 64;
    }
  };
  /** The prompts without an answer yet. */
  private final java.util.Set<String> waiting = new java.util.HashSet<>();
  private String sent = "";
  private boolean bound;
  private volatile boolean told;
  /** Guarded by this: the script in the engine, and which of ours it is. */
  private String scriptId;
  private int version;

  WebBridge(WebPage page) {
    this.page = page;
  }

  private static synchronized Handler thread() {
    if (thread == null) {
      HandlerThread t = new HandlerThread("JavaBridge");
      t.start();
      thread = new Handler(t.getLooper());
    }
    return thread;
  }

  void add(Object object, String name) {
    if (object == null || name == null) return;
    remove(name);
    int id = lastId.incrementAndGet();
    objects.put(id, object);
    names.put(name, id);
    changed();
  }

  void remove(String name) {
    // The object stays: the page that has it may still call it.
    if (names.remove(name) != null) changed();
  }

  /** The page may go to its next document by itself: the engine is told soon, and once for several changes. */
  void changed() {
    if (told || !page.open()) return;
    told = true;
    WebViews.main(() -> {
      told = false;
      if (page.open()) beforeLoad();
    });
  }

  void close() {
    objects.clear();
  }

  /** The next document gets the interfaces the app has by now, as on a device. */
  void beforeLoad() {
    String source = source();
    if (source.equals(sent)) return;
    sent = source;
    if (!bound && !names.isEmpty()) {
      bound = true;
      page.prepare("Runtime.addBinding", "name", binding);
    }
    int now;
    String old;
    synchronized (this) {
      now = ++version;
      old = scriptId;
      scriptId = null;
    }
    if (old != null) page.prepare("Page.removeScriptToEvaluateOnNewDocument", "identifier", old);
    if (source.isEmpty()) return;
    page.prepare("Page.addScriptToEvaluateOnNewDocument", json("source", source), (r, error) -> {
      if (r == null) return;
      String id = r.optString("identifier");
      synchronized (this) {
        if (version == now) {
          scriptId = id;
          return;
        }
      }
      page.send("Page.removeScriptToEvaluateOnNewDocument", "identifier", id);
    });
  }

  private String source() {
    StringBuilder b = new StringBuilder();
    if (!page.settings.getDomStorageEnabled()) {
      b.append("for(const s of ['localStorage','sessionStorage'])Object.defineProperty(window,s,{get:()=>null,configurable:true});");
    }
    if (!names.isEmpty()) {
      JSONObject all = new JSONObject();
      names.forEach((name, id) -> {
        try {
          Object o = objects.get(id);
          if (o != null) all.put(name, json("o", id, "m", methods(o)));
        } catch (JSONException e) {
          throw new IllegalArgumentException(e);
        }
      });
      b.append(PAGE.replace("$BINDING", binding).replace("$SECRET", secret).replace("$ALL", all.toString()));
    }
    return b.toString();
  }

  private static final String PAGE = """
      (() => {
        'use strict';
        const raw = window.$BINDING; delete window.$BINDING;
        if (!raw) return;
        const ask = window.prompt.bind(window), str = JSON.stringify, parse = JSON.parse, E = Error, ids = new WeakMap(),
            get = WeakMap.prototype.get.bind(ids), set = WeakMap.prototype.set.bind(ids), list = Array.isArray,
            view = ArrayBuffer.isView, from = Array.from, me = Math.random().toString(36).slice(2), O = Object,
            define = Object.defineProperty, S = String, secret = '$SECRET',  // not in a function: its text is anybody's
            create = O.create, P = Proxy, keysOf = Reflect.ownKeys, own = Reflect.getOwnPropertyDescriptor, open = O.isExtensible,
            define0 = Reflect.defineProperty;
        let n = 0;
        const arg = v => {
          const t = typeof v;
          if (v === null) return ['z'];
          if (t === 'undefined') return ['u'];
          if (t === 'string') return ['s', v];
          if (t === 'boolean') return ['b', v];
          if (t === 'number') return ['n', v !== v || v === Infinity || v === -Infinity || O.is(v, -0) ? S(O.is(v, -0) ? '-0.0' : v) : v];
          if (list(v) || view(v)) { const a = from(v), r = []; for (let i = 0; i < a.length; i++) r[i] = arg(a[i]); return ['a', r]; }
          const id = t === 'object' && get(v);
          return id ? ['j', id] : ['o'];
        };
        // A device answers the methods from the object's interceptor: they are its own properties to look at, and yet
        // Object.freeze does not fix them, so a Proxy in front of a frozen object may answer a method with its own
        // function (as a fixed property its `get` would throw). Hence the methods on a prototype, and a Proxy that
        // lists them as the object's own until it is sealed.
        const wrap = (o, methods) => {
          const proto = {}, is = create(null), t = create(proto);
          const copy = d => { const n = create(null), s = keysOf(d); for (let i = 0; i < s.length; i++) n[s[i]] = d[s[i]]; return n; };
          const shown = (t, k) => {  // nothing here inherits: what a page hangs on Object.prototype is no trap or attribute
            const d = own(t, k);
            if (d) return copy(d);
            if (!open(t) || typeof k !== 'string' || !is[k]) return d;
            const n = create(null);
            n.value = proto[k]; n.writable = n.enumerable = n.configurable = true;
            return n;
          };
          const h = create(null);
          h.ownKeys = t => {
            const k = keysOf(t);
            if (open(t)) for (let i = 0; i < methods.length; i++) if (!own(t, methods[i])) k[k.length] = methods[i];
            return k;
          };
          h.getOwnPropertyDescriptor = shown;
          h.defineProperty = (t, k, d) => {  // over a method: what the page leaves out stays as it was shown
            const was = !own(t, k) && shown(t, k), n = copy(d);
            if (was) {
              if ('get' in n || 'set' in n) { delete was.value; delete was.writable; }
              for (const a in was) if (!(a in n)) n[a] = was[a];
            }
            return define0(t, k, n);
          };
          const w = new P(t, h);
          set(w, o);
          for (let i = 0; i < methods.length; i++) {
            const m = methods[i];
            is[m] = 1;
            define(proto, m, {enumerable: true, configurable: true, writable: true, value: function() {
              const a = [], k = me + ++n;
              for (let j = 0; j < arguments.length; j++) a[j] = arg(arguments[j]);
              raw(str({k, o, m, a}));
              const said = ask(secret, k);
              if (said === null) return undefined;
              const r = parse(said);
              if (r.e !== undefined) throw new E(r.e);
              if (r.o !== undefined) return wrap(r.o, r.m);
              if (r.n !== undefined) return +r.n;
              return r.v;
            }});
          }
          return w;
        };
        const all = $ALL;
        for (const k in all) window[k] = wrap(all[k].o, all[k].m);
      })();
      """;

  private static JSONArray methods(Object o) {
    JSONArray a = new JSONArray();
    java.util.TreeSet<String> all = new java.util.TreeSet<>();
    for (Method m : o.getClass().getMethods()) if (m.isAnnotationPresent(JavascriptInterface.class)) all.add(m.getName());
    all.forEach(a::put);
    return a;
  }

  // ---------------------------------------------------------------- on the reading thread

  /** A binding's call: the page says what it wants. */
  void called(JSONObject p) {
    if (!p.optString("name").equals(binding)) return;
    try {
      run(new JSONObject(p.optString("payload")));
    } catch (JSONException e) {
      // not of our script
    }
  }

  /** Whether that dialog is a call that waits. */
  boolean waits(JSONObject dialog) {
    if (!dialog.optString("type").equals("prompt") || !dialog.optString("message").equals(secret)) return false;
    String k = dialog.optString("defaultPrompt"), answer;
    synchronized (answers) {
      answer = answers.remove(k);
      if (answer == null) waiting.add(k);
    }
    if (answer != null) say(answer);
    return true;
  }

  private void say(String answer) {
    page.send("Page.handleJavaScriptDialog", "accept", true, "promptText", answer);
  }

  /** At once: the engine opens no prompt in a beforeunload, whose calls would never be made. */
  private void run(JSONObject c) {
    thread().post(() -> {
      String answer;
      try {
        answer = answer(c).toString();
      } catch (JSONException e) {
        answer = json("e", "Java bridge method can't be invoked").toString();
      }
      synchronized (answers) {
        if (!waiting.remove(c.optString("k"))) {
          answers.put(c.optString("k"), answer);
          return;
        }
      }
      say(answer);
    });
  }

  // ---------------------------------------------------------------- on JavaBridge

  private JSONObject answer(JSONObject c) throws JSONException {
    Object target = objects.get(c.optInt("o"));
    if (target == null) return json("e", "Java object is gone");
    String name = c.optString("m");
    JSONArray args = c.optJSONArray("a");
    Method method = null;
    for (Method m : target.getClass().getMethods()) {
      if (m.getName().equals(name) && m.isAnnotationPresent(JavascriptInterface.class) && m.getParameterCount() == args.length()) {
        method = m;
        break;
      }
    }
    if (method == null) return json("e", "Method not found");
    Object[] a = new Object[args.length()];
    for (int i = 0; i < a.length; i++) a[i] = value(args.getJSONArray(i), method.getParameterTypes()[i]);
    Object result;
    try {
      method.setAccessible(true);
      result = method.invoke(target, a);
    } catch (InvocationTargetException e) {
      Log.w("JavaBridge", "a method of the page's interface threw", e.getCause());
      return json("e", "Java exception was raised during method invocation");
    } catch (ReflectiveOperationException | RuntimeException e) {
      return json("e", "Java bridge method invocation error");
    }
    Class<?> type = method.getReturnType();
    if (type == void.class || type.isArray()) return new JSONObject();
    if (result == null) return type == String.class ? new JSONObject() : json("v", JSONObject.NULL);
    if (type == String.class || type == boolean.class) return json("v", result);
    if (type == char.class) return json("v", (int) (Character) result);
    if (type.isPrimitive()) {
      double d = ((Number) result).doubleValue();
      return Double.isNaN(d) || Double.isInfinite(d) ? json("n", Double.toString(d)) : json("v", result);
    }
    if (result instanceof String s && type == CharSequence.class) return json("v", s);
    int id = lastId.incrementAndGet();
    objects.put(id, result);
    return json("o", id, "m", methods(result));
  }

  /** A script's value as the parameter's type, by the rules of Android's WebView (Chromium's java bridge). */
  private Object value(JSONArray v, Class<?> type) throws JSONException {
    String kind = v.getString(0);
    if (type.isPrimitive()) {
      if (type == boolean.class) return kind.equals("b") && v.getBoolean(1);
      if (!kind.equals("n")) return number(0, type);
      return number(v.get(1) instanceof Number n ? n.doubleValue() : Double.parseDouble(v.getString(1)), type);
    }
    if (type == String.class || type == CharSequence.class) {
      return switch (kind) {
        case "s" -> v.getString(1);
        case "b" -> Boolean.toString(v.getBoolean(1));
        case "n" -> text(v.get(1));
        case "u" -> "undefined";
        default -> null;
      };
    }
    if (kind.equals("j")) {
      Object o = objects.get(v.getInt(1));
      return type.isInstance(o) ? o : null;
    }
    if (type.isArray() && kind.equals("a")) {
      Class<?> of = type.getComponentType();
      if (!of.isPrimitive() && of != String.class) return null;
      JSONArray all = v.getJSONArray(1);
      Object a = Array.newInstance(of, all.length());
      for (int i = 0; i < all.length(); i++) Array.set(a, i, value(all.getJSONArray(i), of));
      return a;
    }
    return null;
  }

  private static String text(Object n) {
    if (!(n instanceof Number)) return n.toString().equals("-0.0") ? "0" : n.toString().equals("Infinity") ? "inf"
        : n.toString().equals("-Infinity") ? "-inf" : "nan";
    double d = ((Number) n).doubleValue();
    return d == Math.rint(d) && Math.abs(d) <= Integer.MAX_VALUE ? Integer.toString((int) d)
        : new BigDecimal(d).round(new java.math.MathContext(6)).stripTrailingZeros().toString();
  }

  private static Object number(double d, Class<?> type) {
    if (type == int.class) return (int) d;
    if (type == long.class) return (long) d;
    if (type == double.class) return d;
    if (type == float.class) return (float) d;
    if (type == short.class) return (short) (int) d;
    if (type == byte.class) return (byte) (int) d;
    return (char) (int) d;
  }
}
