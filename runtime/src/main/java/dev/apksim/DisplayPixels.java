package dev.apksim;

import android.app.Application;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowSimDisplayManagerGlobal;

/**
 * Qualifiers with the display's own pixels. A qualifier string has the display's size in whole dp, and Robolectric's
 * display is those dp times the density, cut to whole pixels: 1080x2340 px at 420 dpi (411x891 dp) was
 * 1078x2338 to the app and the renderer while the Mac window, sized from {@link Device#widthPx}, was 1080x2340, and
 * copying a frame into it read past the frame's end (SIGSEGV in nativePresent). Every change of the display's
 * qualifiers goes through here with the size it is to have, so the app, the renderer and the window agree on it.
 */
public final class DisplayPixels {
  private DisplayPixels() {}

  /** RuntimeEnvironment.setQualifiers for a default display of {@code width} x {@code height} px. Main thread. */
  static void setQualifiers(String qualifiers, int width, int height) {
    change(width, height, () -> RuntimeEnvironment.setQualifiers(qualifiers));
  }

  /** Runs a change of the default display's qualifiers that leaves it {@code width} x {@code height} px. */
  static void change(int width, int height, Runnable change) {
    ShadowSimDisplayManagerGlobal.withPixels(width, height, change);
    // The display has them; Robolectric gave these two the metrics it computed.
    apply(Resources.getSystem(), width, height);
    Application app = RuntimeEnvironment.getApplication();
    if (app != null) apply(app.getResources(), width, height);
    // Robolectric gives xdpi and ydpi the density, where the display has a named device's own (DeviceFigures).
    DeviceFigures.panel(Resources.getSystem().getDisplayMetrics());
    if (app != null) DeviceFigures.panel(app.getResources().getDisplayMetrics());
  }

  /**
   * The size of the screen a running launch's Application starts with (SimRunner.forLaunch gives Robolectric its
   * qualifiers), or null for a test run and a standby's warm-up, whose screen comes after it. {@code c} and {@code m}, which Robolectric makes the
   * first Resources from, get it here, so attachBaseContext measures what the activities will.
   */
  public static int[] launching(Configuration c, DisplayMetrics m) {
    if (TestActivities.testRun() || System.getProperty("apksim.qualifiers") == null) return null;
    Device d = Device.peek();
    exact(c, m, d.widthPx(), d.heightPx());
    return new int[] {d.widthPx(), d.heightPx()};
  }

  private static void apply(Resources r, int width, int height) {
    DisplayMetrics m = new DisplayMetrics();
    m.setTo(r.getDisplayMetrics());
    Configuration c = new Configuration(r.getConfiguration());
    if (exact(c, m, width, height)) r.updateConfiguration(c, m);
  }

  private static boolean exact(Configuration c, DisplayMetrics m, int width, int height) {
    boolean changed = false;
    if (rounded(m.widthPixels, m.heightPixels, width, height, m.density)) {
      m.widthPixels = m.noncompatWidthPixels = width;
      m.heightPixels = m.noncompatHeightPixels = height;
      changed = true;
    }
    // The window's bounds in the configuration, which WindowMetrics reads (Compose's containerSize, window size classes).
    Rect bounds = c.windowConfiguration.getMaxBounds();
    if (rounded(bounds.width(), bounds.height(), width, height, m.density)) {
      Rect display = new Rect(0, 0, width, height);
      c.windowConfiguration.setBounds(display);
      c.windowConfiguration.setAppBounds(display);
      c.windowConfiguration.setMaxBounds(display);
      changed = true;
    }
    return changed;
  }

  private static boolean rounded(int w, int h, int width, int height, float density) {
    return (w != width || h != height) && ShadowSimDisplayManagerGlobal.sameSize(w, h, width, height, density);
  }
}
