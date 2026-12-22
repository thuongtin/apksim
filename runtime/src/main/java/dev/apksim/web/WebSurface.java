package dev.apksim.web;

import static dev.apksim.web.WebEngine.json;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebView;
import dev.apksim.ThreadQos;
import dev.apksim.WebViews;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A page's picture and its input. The engine draws the page off screen at the view's size and density and sends each
 * changed picture; the view shows the last one, at the scroll position that the picture has. Touches, wheel and keys go
 * to the engine, which scrolls and flings by itself (docs/internals/browser.md "WebView").
 */
final class WebSurface {
  /** A picture above this, coming often, is sent as JPEG until the page rests: a photo as PNG halves the frame rate. */
  private static final int LARGE = 1_100_000;

  private static ExecutorService decoder;

  private final WebPage page;
  private final WebView view;
  private final WebView.PrivateAccess access;
  private final Handler main = new Handler(Looper.getMainLooper());
  final float density;

  // The main thread's.
  private Bitmap front;
  private boolean paused, casting, fresh;
  private int width, height;
  private String told = "";
  private int background = Color.WHITE;
  private float pageScale = 1;
  private boolean ours;
  int contentWidth, contentHeight, preferredHeight;
  private boolean contentSized;

  // The decoding thread's: three pictures in turn, so that the one shown and the one before it are never written to.
  private final Bitmap[] ring = new Bitmap[3];
  private int next;

  private volatile boolean jpeg;
  private int large;
  private long largeSince;

  WebSurface(WebPage page, WebView.PrivateAccess access) {
    this.page = page;
    this.view = page.view;
    this.access = access;
    this.density = view.getContext().getResources().getDisplayMetrics().density;
  }

  private static synchronized ExecutorService decoder() {
    if (decoder == null) {
      decoder = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> {
          ThreadQos.ui();
          r.run();
        }, "apksim-webview-draw");
        t.setDaemon(true);
        return t;
      });
    }
    return decoder;
  }

  // ---------------------------------------------------------------- the page's window

  void opened() {
    page.prepare("Emulation.setTouchEmulationEnabled", "enabled", true, "maxTouchPoints", 5);
    page.prepare("Emulation.setFocusEmulationEnabled", "enabled", true);
    page.prepare("Emulation.setScrollbarsHidden", "hidden", true);
    metrics();
    backgroundColor(background);
    visibility();
  }

  /** Before a load: the size is right from the first layout on. */
  void beforeLoad() {
    metrics();
  }

  void sized(int w, int h) {
    width = w;
    height = h;
    metrics();
    visibility();
  }

  void metrics() {
    if (!page.open()) return;
    android.util.DisplayMetrics d = view.getContext().getResources().getDisplayMetrics();
    int w = (int) Math.ceil((width > 0 ? width : d.widthPixels) / density);
    int h = (int) Math.ceil((height > 0 ? height : d.heightPixels) / density);
    boolean wide = page.settings.getUseWideViewPort();
    String scheme = dark() ? "dark" : "light";
    String now = w + "x" + h + wide + scheme;
    if (now.equals(told)) return;
    told = now;
    page.prepare("Emulation.setDeviceMetricsOverride", "width", w, "height", h, "deviceScaleFactor", 0, "mobile", wide);
    page.prepare("Emulation.setEmulatedMedia", "features",
        new JSONArray().put(json("name", "prefers-color-scheme", "value", scheme)));
  }

  /** From Android 13 on a page follows its app's theme; before that it was light unless the app said otherwise. */
  private boolean dark() {
    Context c = view.getContext();
    if (c.getApplicationInfo().targetSdkVersion < 33) return false;
    android.util.TypedValue v = new android.util.TypedValue();
    return c.getTheme().resolveAttribute(android.R.attr.isLightTheme, v, true) && v.data == 0;
  }

  void backgroundColor(int color) {
    background = color;
    view.invalidate();
    if (!page.open()) return;
    page.prepare("Emulation.setDefaultBackgroundColorOverride", "color", json("r", Color.red(color), "g", Color.green(color),
        "b", Color.blue(color), "a", Color.alpha(color) / 255.0));
  }

  void pause(boolean on) {
    paused = on;
    visibility();
  }

  boolean paused() {
    return paused;
  }

  /** Pictures only while somebody can see them. */
  void visibility() {
    if (!page.open()) return;
    boolean now = !paused && view.isAttachedToWindow() && view.getWindowVisibility() == View.VISIBLE && view.isShown()
        && width > 0 && height > 0;
    if (now == casting) return;
    casting = now;
    if (now) cast();
    else page.send("Page.stopScreencast");
  }

  private void cast() {
    if (jpeg) page.send("Page.startScreencast", "format", "jpeg", "quality", 90, "everyNthFrame", 1);
    else page.send("Page.startScreencast", "format", "png", "everyNthFrame", 1);
  }

  // ---------------------------------------------------------------- pictures

  /** On the reading thread. The engine sends the next ones as earlier ones are acknowledged. */
  void frame(byte[] image, JSONObject params) {
    decoder().execute(() -> {
      Bitmap b = null;
      try {
        b = decode(image);
      } catch (RuntimeException | OutOfMemoryError e) {
        android.util.Log.w("WebView", "a picture of the page: " + e);
      }
      Bitmap shown = b;
      WebViews.main(() -> show(shown, image.length, params));
    });
  }

  private Bitmap decode(byte[] image) {
    BitmapFactory.Options o = new BitmapFactory.Options();
    o.inScaled = false;
    o.inMutable = true;
    o.inJustDecodeBounds = true;
    BitmapFactory.decodeByteArray(image, 0, image.length, o);
    o.inJustDecodeBounds = false;
    Bitmap old = ring[next];
    if (old != null && old.getWidth() == o.outWidth && old.getHeight() == o.outHeight) o.inBitmap = old;
    Bitmap b = BitmapFactory.decodeByteArray(image, 0, image.length, o);
    if (b != old && old != null) main.postDelayed(old::recycle, 500);  // the main thread may still show it
    ring[next] = b;
    next = (next + 1) % ring.length;
    return b;
  }

  private void show(Bitmap b, int bytes, JSONObject params) {
    page.send("Page.screencastFrameAck", "sessionId", params.optInt("sessionId"));
    if (b == null || ended) return;
    front = b;
    fresh = true;
    JSONObject m = params.optJSONObject("metadata");
    pageScale = (float) m.optDouble("pageScaleFactor", 1);
    int x = Math.round((float) m.optDouble("scrollOffsetX") * density * pageScale);
    int y = Math.round((float) m.optDouble("scrollOffsetY") * density * pageScale);
    ours = true;
    try {
      if (x != view.getScrollX() || y != view.getScrollY()) access.super_scrollTo(x, y);
    } finally {
      ours = false;
    }
    view.postInvalidateOnAnimation();
    format(bytes);
  }

  private final Runnable rest = this::rest;

  private void rest() {
    if (!jpeg) return;
    jpeg = false;
    large = 0;
    if (casting) {
      page.send("Page.stopScreencast");
      cast();
    }
  }

  private void format(int bytes) {
    if (jpeg) {
      main.removeCallbacks(rest);
      main.postDelayed(rest, 300);
      return;
    }
    long now = SystemClock.uptimeMillis();
    if (bytes < LARGE || Color.alpha(background) != 255) {
      large = 0;
      return;
    }
    if (large == 0 || now - largeSince > 400) {
      large = 1;
      largeSince = now;
    } else if (++large >= 4) {
      jpeg = true;
      page.send("Page.stopScreencast");
      cast();
      main.postDelayed(rest, 300);
    }
  }

  void committed() {
    contentSized = false;
  }

  private boolean ended;

  void ended() {
    ended = true;
    casting = false;
    front = null;
    view.invalidate();
  }

  void draw(Canvas c) {
    int x = view.getScrollX(), y = view.getScrollY();
    if (page.missing != null) {
      notice(c, x, y);
      return;
    }
    if (front == null || !fresh) {
      if (Color.alpha(background) != 0) {
        c.save();
        c.clipRect(x, y, x + view.getWidth(), y + view.getHeight());
        c.drawColor(background);
        c.restore();
      }
      return;
    }
    c.drawBitmap(front, x, y, null);
  }

  private void notice(Canvas c, int x, int y) {
    c.save();
    c.translate(x, y);
    c.clipRect(0, 0, view.getWidth(), view.getHeight());
    c.drawColor(Color.WHITE);
    TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    p.setColor(0xff555555);
    p.setTextSize(14 * density);
    int pad = (int) (16 * density), w = view.getWidth() - 2 * pad;
    if (w > 0) {
      String text = "apksim: this WebView shows nothing.\n\n" + page.missing;
      c.translate(pad, pad);
      StaticLayout.Builder.obtain(text, 0, text.length(), p, w).setAlignment(Layout.Alignment.ALIGN_NORMAL).build().draw(c);
    }
    c.restore();
  }

  // ---------------------------------------------------------------- scrolling and size

  /** The view was scrolled: by the page's picture, or by the app, which the page has to follow. */
  void scrolled(int x, int y) {
    if (ours || !page.open()) return;
    float s = density * pageScale;
    page.evaluate("scrollTo({left:" + x / s + ",top:" + y / s + ",behavior:'instant'})", true, null);
  }

  int range(boolean vertical) {
    int content = Math.round((vertical ? contentHeight : contentWidth) * density * pageScale);
    return Math.max(content, vertical ? view.getHeight() : view.getWidth());
  }

  /** What our script in the page tells. */
  void said(JSONObject o) {
    if (o.has("h")) {
      contentWidth = o.optInt("w");
      contentHeight = o.optInt("h");
      preferredHeight = o.optInt("p");
      contentSized = true;
      android.view.ViewGroup.LayoutParams l = view.getLayoutParams();
      if (l != null && (l.height == -2 || l.width == -2)
          && Math.round(preferredHeight * density) != view.getMeasuredHeight()) {
        view.requestLayout();
      }
    } else if (o.has("l")) {
      WebServices.choose(page, o);
    } else if (o.has("i")) {
      JSONObject f = o.optJSONObject("f");
      String frame = o.optString("i");
      if (f == null) {
        if (!frame.equals(fieldFrame)) return;
        field = null;
        InputMethodManager imm = view.getContext().getSystemService(InputMethodManager.class);
        if (view.isFocused()) imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        return;
      }
      boolean other = field == null || !frame.equals(fieldFrame) || !field.optString("k").equals(f.optString("k"));
      field = f;
      fieldFrame = frame;
      if (other) {
        InputMethodManager imm = view.getContext().getSystemService(InputMethodManager.class);
        imm.restartInput(view);
        if (SystemClock.uptimeMillis() - lastGesture < 1500) imm.showSoftInput(view, 0);
      }
    }
  }

  void measure(int widthSpec, int heightSpec) {
    int w = View.MeasureSpec.getSize(widthSpec), h = View.MeasureSpec.getSize(heightSpec);
    int cw = Math.round(contentWidth * density), ch = Math.round(preferredHeight * density);
    int wm = View.MeasureSpec.getMode(widthSpec), hm = View.MeasureSpec.getMode(heightSpec);
    if (wm == View.MeasureSpec.UNSPECIFIED) w = contentSized ? cw : 0;
    if (hm == View.MeasureSpec.UNSPECIFIED || hm == View.MeasureSpec.AT_MOST && contentSized && ch < h) h = contentSized ? ch : 0;
    access.setMeasuredDimension(w, h);
  }

  // ---------------------------------------------------------------- touch

  /** When the user last touched or typed: any thread asks. */
  private volatile long lastGesture = -10_000;
  private boolean moving, tooFar, disallowed, longPressed, touching;
  private JSONObject nextMove;
  private float downX, downY;
  private volatile CompletableFuture<JSONObject> hit;
  private volatile int scrollable;

  boolean touchedRecently() {
    return SystemClock.uptimeMillis() - lastGesture < 5000;
  }

  private final Runnable longPress = this::longPress;

  private void longPress() {
    if (!touching || tooFar) return;
    if (access.super_performLongClick()) {
      longPressed = true;
      nextMove = null;
      page.input("Input.dispatchTouchEvent", json("type", "touchCancel", "touchPoints", new JSONArray()), null);
    }
  }

  boolean touch(MotionEvent e) {
    if (!page.open() || page.missing != null) return false;
    int action = e.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      down(e);
    } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
      main.removeCallbacks(longPress);
      disallow();
      nextMove = null;
      if (!longPressed) send("touchStart", points(e, -1));
    } else if (action == MotionEvent.ACTION_MOVE) {
      if (!longPressed) moved(e);
    } else if (action == MotionEvent.ACTION_POINTER_UP) {
      if (nextMove != null) flushMove();
      if (!longPressed) send("touchMove", points(e, e.getActionIndex()));
    } else if (action == MotionEvent.ACTION_UP) {
      lastGesture = SystemClock.uptimeMillis();
      end("touchEnd");
    } else if (action == MotionEvent.ACTION_CANCEL) {
      end("touchCancel");
    }
    return true;
  }

  private void down(MotionEvent e) {
    lastGesture = SystemClock.uptimeMillis();
    if (view.isFocusable() && !view.isFocused()) view.requestFocus();
    touching = true;
    tooFar = disallowed = longPressed = false;
    downX = e.getX();
    downY = e.getY();
    hitAt(downX, downY);
    nextMove = null;
    send("touchStart", points(e, -1));
    main.postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
  }

  private void moved(MotionEvent e) {
    float dx = e.getX() - downX, dy = e.getY() - downY;
    if (!tooFar && Math.hypot(dx, dy) > ViewConfiguration.get(view.getContext()).getScaledTouchSlop()) {
      tooFar = true;
      main.removeCallbacks(longPress);
      int way = Math.abs(dx) > Math.abs(dy) ? dx > 0 ? 1 : 2 : dy > 0 ? 4 : 8;
      if ((scrollable & way) != 0) disallow();
    }
    JSONObject move = json("type", "touchMove", "touchPoints", points(e, -1));
    // One at a time: the engine answers a move when the page has dealt with it.
    if (moving) nextMove = move;
    else move(move);
  }

  private void end(String type) {
    main.removeCallbacks(longPress);
    touching = false;
    if (longPressed) return;
    if (nextMove != null) flushMove();
    send(type, new JSONArray());
  }

  private void flushMove() {
    page.input("Input.dispatchTouchEvent", nextMove, null);
    nextMove = null;
  }

  private void disallow() {
    if (disallowed || view.getParent() == null) return;
    disallowed = true;
    view.getParent().requestDisallowInterceptTouchEvent(true);
  }

  private void move(JSONObject m) {
    moving = true;
    page.input("Input.dispatchTouchEvent", m, (r, error) -> WebViews.main(() -> {
      moving = false;
      JSONObject n = nextMove;
      nextMove = null;
      if (n != null) move(n);
    }));
  }

  private void send(String type, JSONArray points) {
    page.input("Input.dispatchTouchEvent", json("type", type, "touchPoints", points), null);
  }

  private JSONArray points(MotionEvent e, int without) {
    JSONArray a = new JSONArray();
    for (int i = 0; i < e.getPointerCount(); i++) {
      if (i != without) a.put(json("x", e.getX(i) / (double) density, "y", e.getY(i) / (double) density, "id", e.getPointerId(i)));
    }
    return a;
  }

  private void hitAt(float x, float y) {
    CompletableFuture<JSONObject> f = new CompletableFuture<>();
    hit = f;
    scrollable = 0;
    page.evaluate("apksimHit(" + x / density + "," + y / density + ")", true, v -> {
      JSONObject o = v instanceof JSONObject j ? j : new JSONObject();
      scrollable = o.optInt("s");
      f.complete(o);
    });
  }

  /** What is under the last touch: type t, its extra x, and href, text and src. */
  JSONObject hit() {
    CompletableFuture<JSONObject> f = hit;
    if (f == null) return new JSONObject();
    try {
      return f.get(300, TimeUnit.MILLISECONDS);
    } catch (Exception e) {
      return new JSONObject();
    }
  }

  boolean generic(MotionEvent e) {
    if (e.getActionMasked() != MotionEvent.ACTION_SCROLL || !e.isFromSource(InputDevice.SOURCE_CLASS_POINTER) || !page.open()) return false;
    float f = ViewConfiguration.get(view.getContext()).getScaledVerticalScrollFactor() / density;
    page.input("Input.dispatchMouseEvent", json("type", "mouseWheel", "x", e.getX() / (double) density, "y", e.getY() / (double) density,
        "deltaX", -e.getAxisValue(MotionEvent.AXIS_HSCROLL) * f, "deltaY", -e.getAxisValue(MotionEvent.AXIS_VSCROLL) * f), null);
    return true;
  }

  // ---------------------------------------------------------------- keys and text

  /** The field with the focus, as our script told of it, or null. */
  JSONObject field;
  private String fieldFrame;

  boolean key(KeyEvent e) {
    int code = e.getKeyCode();
    if (!page.open() || page.missing != null || page.client.shouldOverrideKeyEvent(view, e) || e.isSystem()
        || code == KeyEvent.KEYCODE_ESCAPE && field == null) {
      return access.super_dispatchKeyEvent(e);
    }
    lastGesture = SystemClock.uptimeMillis();
    if (e.getAction() == KeyEvent.ACTION_MULTIPLE) {
      if (e.getCharacters() != null) insert(e.getCharacters());
      return true;
    }
    boolean down = e.getAction() == KeyEvent.ACTION_DOWN, command = e.isCtrlPressed() || e.isMetaPressed();
    if (command && !e.isAltPressed() && (code == KeyEvent.KEYCODE_C || code == KeyEvent.KEYCODE_X || code == KeyEvent.KEYCODE_V)) {
      if (down) clipboard(code);
      return true;
    }
    WebKeys.Key k = WebKeys.of(e);
    if (k == null) return access.super_dispatchKeyEvent(e);
    int modifiers = (e.isAltPressed() ? 1 : 0) | (command ? 2 : 0) | (e.isShiftPressed() ? 8 : 0);
    JSONObject o = json("modifiers", modifiers, "key", k.key(), "code", k.code(), "windowsVirtualKeyCode", k.virtual(),
        "autoRepeat", e.getRepeatCount() > 0);
    String text = down && !command ? k.text() : "";
    try {
      o.put("type", !down ? "keyUp" : text.isEmpty() ? "rawKeyDown" : "keyDown");
      if (!text.isEmpty()) o.put("text", text).put("unmodifiedText", text);
      if (down && command && code == KeyEvent.KEYCODE_A) o.put("commands", new JSONArray().put("selectAll"));
      if (down && command && code == KeyEvent.KEYCODE_Z) o.put("commands", new JSONArray().put(e.isShiftPressed() ? "redo" : "undo"));
    } catch (org.json.JSONException x) {
      throw new IllegalArgumentException(x);
    }
    page.input("Input.dispatchKeyEvent", o, null);
    return true;
  }

  void insert(String text) {
    lastGesture = SystemClock.uptimeMillis();
    page.input("Input.insertText", json("text", text), null);
  }

  /** Text around the selection, which stays: keys would delete the selection first. POINTS: counted in code points. */
  void delete(int before, int after, boolean points) {
    lastGesture = SystemClock.uptimeMillis();
    page.inputEverywhere("apksimDelete(" + before + "," + after + "," + points + ")", null);
  }

  void press(int keyCode, int times) {
    for (int i = 0; i < times; i++) {
      key(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
      key(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
    }
  }

  void clipboard(int keyCode) {
    ClipboardManager c = view.getContext().getSystemService(ClipboardManager.class);
    if (keyCode == KeyEvent.KEYCODE_V) {
      ClipData d = c.getPrimaryClip();
      if (d != null && d.getItemCount() > 0) insert(d.getItemAt(0).coerceToText(view.getContext()).toString());
      return;
    }
    // Every frame is asked, and the one with the focus answers.
    page.inputEverywhere("apksimSelected(" + (keyCode == KeyEvent.KEYCODE_X) + ")", v -> {
      if (v instanceof String s && !s.isEmpty()) page.post(() -> c.setPrimaryClip(ClipData.newPlainText(null, s)));
    });
  }
}
