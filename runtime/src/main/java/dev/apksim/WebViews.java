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

  /** The sandbox of {@code --no-network} is around this process; not with {@code --no-sandbox}. */
  private static final boolean NO_NETWORK = Boolean.getBoolean("apksim.loopbackOnly");

  /**
   * Which engine draws the pages of this process's WebViews, as SimRunner registers its shadows. False: the instance's own Chromium
   * ({@code dev.apksim.web}), which has the slot's profile, its proxy and its sandbox, or says why there is none. True: the
   * system's WebKit ({@code dev.apksim.webview}; {@link #hasWebKit}), for a test run, which has no slot, where {@code -Dapksim.webview=webkit}
   * asks for it, and on Linux, which has no Chromium of the instance's. WebKit's processes run outside the launcher's sandbox and do not know the proxy, so with a proxy it is never
   * WebKit ({@link #proxy}; {@code webview.Mac.start} asks again, for a standby made before there was one), nor in a beamed
   * app. Nor in the sandbox of {@code --no-network}: WebKit's network process ends at once in an app that may not look
   * {@code com.apple.nsurlsessiond} up, and that sandbox keeps the app from it (network.md "What --no-network holds").
   * {@code -Dapksim.webview=false}: neither.
   */
  public static boolean webKit() {
    String wanted = System.getProperty("apksim.webview", "");
    return hasWebKit() && !Boolean.getBoolean("apksim.beamSandbox") && !wanted.equals("false") && proxy() == null && !NO_NETWORK
        && (wanted.equals("webkit") || System.getProperty("apksim.instrument") != null || !HostOs.MAC);
  }

  /** WKWebView on macOS; on Linux WebKitGTK, where libwebview.so was built. */
  private static boolean hasWebKit() {
    return HostOs.MAC
        || System.getProperty("apksim.runtime") != null && java.nio.file.Files.isRegularFile(HostOs.runtimeLib("libwebview"));
  }

  /** Set while an engine runs: keeps its cookies and ends it. At most a couple of seconds. */
  public static volatile Runnable atExit;

  /**
   * {@code webconsole off|errors|all}: what a page's console line says of an object argument. A device's line names
   * the object and no more; the contents are read there with a remote inspector, which a page here has not.
   * 0 leaves the line alone, 1 adds the contents for console.error, warn and assert, 2 for every level.
   */
  public static volatile int consoleObjects;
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
    if ("false".equals(System.getProperty("apksim.webview"))) return "it is turned off (-Dapksim.webview=false)";
    if (proxy() != null && System.getProperty("apksim.instrument") != null) return "a test run's pages do not go through a proxy, and one is set";
    if (NO_NETWORK && System.getProperty("apksim.instrument") != null) return "the sandbox of --no-network keeps the Mac's WebKit from starting";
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

  /** {@code navigator.hardwareConcurrency}: what {@code Runtime.availableProcessors} tells the app, or 0 where that is the host's own. */
  public static int processors() {
    return DeviceFigures.current() == null ? 0 : DeviceFigures.processors();
  }

  /** MemTotal, for {@code navigator.deviceMemory}, or 0 where it is the host's own. */
  public static long memoryKb() {
    return DeviceFigures.memory(0) >> 10;
  }

  /** {@code navigator.platform}: uname's system and machine. */
  public static String platform() {
    return "Linux " + AppProperties.getProperty("os.arch");
  }

  /** The proxy the engine goes through, or null. */
  public static String proxy() {
    return InstanceBrowser.proxy();
  }
}
