package dev.apksim;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * What {@code dev.apksim.web}, the engine behind the app's WebViews, needs of the rest of apksim, and the other way
 * round (docs/internals/browser.md "WebView"). Light: loading it loads nothing of the engine.
 */
public final class WebViews {
  private WebViews() {}

  /** Set while an engine runs: keeps its cookies and ends it. At most a couple of seconds. */
  public static volatile Runnable atExit;
  /** Set by the engine: what a page still does, for {@code settle}, or null. */
  public static volatile Supplier<String> busy;

  /** Every way out of the process that keeps the slot's data, next to {@code SlotDevice.flush}. */
  static void exit() {
    Runnable r = atExit;
    atExit = null;
    if (r == null) return;
    try {
      r.run();
    } catch (Throwable e) {
      System.err.println("[apksim] WebView: its data may not be kept: " + e);
    }
  }

  static String busy() {
    Supplier<String> b = busy;
    return b == null ? null : b.get();
  }

  /** Why WebViews have no engine here, for the user, or null. ~10 ms. Any thread. */
  public static String unavailableReason() {
    return InstanceBrowser.unavailableReason("webview", "a WebView's page");
  }

  /**
   * Starts the slot's engine: Chromium's DevTools protocol, each message ended by a NUL, on its standard input and
   * output. It ends when its input is closed.
   */
  public static Process start(float scale) throws IOException {
    List<String> cmd = new ArrayList<>(InstanceBrowser.command("webview"));
    cmd.addAll(List.of("--scale", Float.toString(scale)));
    return new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
  }

  /** The app's data folder (the slot), or null in a test run. */
  public static Path dataDir() {
    return Host.dataDir();
  }

  /** What the slot keeps outside the app's data, or null in a test run. */
  public static Path deviceDir() {
    return SlotDevice.currentDir();
  }

  /** Runs on the main thread, and wakes the frame loop for it. */
  public static void main(Runnable r) {
    new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    Host.wake();
  }

  /** The app asked for a page that this instance cannot show: said once a run. */
  public static void used(String call) {
    KnownGaps.used("webview", call);
  }

  /** The proxy the engine goes through, or null. */
  public static String proxy() {
    return InstanceBrowser.proxy();
  }
}
