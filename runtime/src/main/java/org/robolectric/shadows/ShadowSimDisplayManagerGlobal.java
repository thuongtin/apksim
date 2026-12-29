package org.robolectric.shadows;

import android.hardware.OverlayProperties;
import android.hardware.display.DisplayManagerGlobal;
import android.hardware.display.HdrConversionMode;
import android.view.Display;
import android.view.DisplayInfo;
import dev.apksim.DeviceFigures;
import dev.apksim.DisplayPixels;
import org.robolectric.android.Bootstrap;
import dev.apksim.Features;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/**
 * The default display's DisplayInfo as a device's: Robolectric fills a bare one, with no HDR capabilities (an app
 * reading display.hdrCapabilities.supportedHdrTypes threw), mode id 0 (which means "no preference" in
 * preferredDisplayModeId, so an app could not ask for the mode), no flags, an unknown type and no timing.
 *
 * <p>In this package because Robolectric's addDisplay and changeDisplay are package-private. They see every
 * DisplayInfo on its way in, so it is completed there, once, with no change of its own for DisplayListeners to hear of,
 * and at Robolectric's setup (a standby's: nothing at launch). Only what is missing is filled in: what a test sets
 * through ShadowDisplay or ShadowDisplayManager stays.
 */
@Implements(value = DisplayManagerGlobal.class, isInAndroidSdk = false)
public class ShadowSimDisplayManagerGlobal extends ShadowDisplayManagerGlobal {
  /** The screen's luminance in nits, as the emulator's SDR screen says. */
  private static final float LUMINANCE = 500f;

  /** The default display's size while {@link #withPixels} runs, else null. Main thread only, as changeDisplay is. */
  private static int[] pixels;

  /**
   * Runs {@code change}, in which every size Robolectric works out for the default display from its dp, cut to whole
   * pixels, is the device's own instead: 1080x2340 px at 420 dpi is 411x891 dp, and those are 1078x2338. Only
   * sizes that differ by the rounding ({@link #sameSize}): another size (a portrait default on the way to a landscape
   * display) is not this one.
   */
  public static void withPixels(int width, int height, Runnable change) {
    int[] outer = pixels;
    pixels = new int[] {width, height};
    try {
      change.run();
    } finally {
      pixels = outer;
    }
  }

  /** Whether w x h is width x height but for the rounding of px to dp (half a dp) and back (less than a pixel). */
  public static boolean sameSize(int w, int h, int width, int height, float density) {
    float most = density / 2 + 1;
    return Math.abs(w - width) <= most && Math.abs(h - height) <= most;
  }

  @Override
  int addDisplay(DisplayInfo info) {
    boolean screen = getNextDisplayId() == Display.DEFAULT_DISPLAY;
    if (screen) {
      // Once: changeDisplay keeps both, so flags a test sets (or takes away) stay.
      if (info.type == Display.TYPE_UNKNOWN) info.type = Display.TYPE_INTERNAL;
      info.flags |= Display.FLAG_SECURE | Display.FLAG_SUPPORTS_PROTECTED_BUFFERS | Display.FLAG_TRUSTED;
      // The Application's first Resources copy these two.
      int[] size = DisplayPixels.launching(Bootstrap.getConfiguration(), Bootstrap.getDisplayMetrics());
      if (size != null) size(info, size[0], size[1]);
      DeviceFigures.panel(Bootstrap.getDisplayMetrics());
    }
    complete(info, screen);
    return super.addDisplay(info);
  }

  @Override
  void changeDisplay(int displayId, DisplayInfo info) {
    if (info != null) {
      if (pixels != null && displayId == Display.DEFAULT_DISPLAY) size(info, pixels[0], pixels[1]);
      complete(info, displayId == Display.DEFAULT_DISPLAY);
    }
    super.changeDisplay(displayId, info);
  }

  private static void size(DisplayInfo info, int width, int height) {
    int w = info.logicalWidth, h = info.logicalHeight;
    if (w == width && h == height || !sameSize(w, h, width, height, info.logicalDensityDpi / 160f)) return;
    Display.Mode[] modes = info.supportedModes;
    if (modes != null && modes.length == 1 && modes[0].getPhysicalWidth() == w && modes[0].getPhysicalHeight() == h) {
      info.supportedModes = new Display.Mode[] {
          new Display.Mode(modes[0].getModeId(), width, height, modes[0].getRefreshRate())};
    }
    // As Robolectric's createDisplayInfo fills them: the app's part is the whole display, and the nominal sizes its sides.
    info.appWidth = width;
    info.appHeight = height;
    info.smallestNominalAppWidth = info.smallestNominalAppHeight = Math.min(width, height);
    info.largestNominalAppWidth = info.largestNominalAppHeight = Math.max(width, height);
    info.logicalWidth = width;
    info.logicalHeight = height;
  }

  private static void complete(DisplayInfo info, boolean screen) {
    if (screen) panel(info);
    Display.Mode[] modes = info.supportedModes;
    if (modes != null && modes.length > 0) {
      Display.Mode m = modes[0];
      if (modes.length == 1 && info.modeId == 0 && m.getModeId() == 0) {
        // At the rate frames are drawn at, or a named device's own, not Robolectric's 60 Hz: an engine or a list sizes
        // its work by it.
        info.supportedModes = new Display.Mode[] {
            new Display.Mode(1, m.getPhysicalWidth(), m.getPhysicalHeight(), Features.displayHz())};
        info.modeId = info.defaultModeId = 1;
      } else if (!has(modes, info.modeId)) {
        info.modeId = info.defaultModeId = m.getModeId();  // a test's modes: the display is in one of them
      }
    }
    if (info.hdrCapabilities == null) {
      info.hdrCapabilities = new Display.HdrCapabilities(new int[0], LUMINANCE, LUMINANCE, 0f);
    }
    if (info.appVsyncOffsetNanos == 0) info.appVsyncOffsetNanos = 1_000_000;
    if (info.presentationDeadlineNanos == 0) info.presentationDeadlineNanos = frameNanos(info);
  }

  private static long frameNanos(DisplayInfo info) {
    float rate = info.getRefreshRate();
    return (long) (1e9 / (rate > 0 ? rate : 60));
  }

  /** A named device's own panel (DeviceFigures): its refresh rate and its pixels per inch, not the density's round number. */
  private static void panel(DisplayInfo info) {
    double ppi = DeviceFigures.ppi();
    if (ppi > 0) info.physicalXDpi = info.physicalYDpi = (float) ppi;
    Display.Mode[] modes = info.supportedModes;
    if (modes == null || modes.length != 1 || modes[0].getModeId() != 0) return;
    float hz = DeviceFigures.refreshRate(modes[0].getRefreshRate());
    if (hz == modes[0].getRefreshRate()) return;
    info.supportedModes = new Display.Mode[] {new Display.Mode(0, modes[0].getPhysicalWidth(), modes[0].getPhysicalHeight(), hz)};
    if (info.presentationDeadlineNanos == 0) info.presentationDeadlineNanos = (long) (1e9 / hz);
  }

  private static boolean has(Display.Mode[] modes, int id) {
    for (Display.Mode m : modes) if (m.getModeId() == id) return true;
    return false;
  }

  /** No headroom over SDR white (DisplayManagerService's answer for a display that reports none). */
  @Implementation(minSdk = 36)
  protected float getHighestHdrSdrRatio(int displayId) {
    DisplayInfo info = getInstance().getDisplayInfo(displayId);
    return info == null || Float.isNaN(info.hdrSdrRatio) ? 1f : Math.max(1f, info.hdrSdrRatio);
  }

  /** Asked for an internal display only; the constructor that reads it is skipped (Robolectric). */
  @Implementation(minSdk = 34)
  protected OverlayProperties getOverlaySupport() {
    return OverlayProperties.getDefault();
  }

  @Implementation(minSdk = 34)
  protected HdrConversionMode getHdrConversionMode() {
    return new HdrConversionMode(HdrConversionMode.HDR_CONVERSION_UNSUPPORTED);
  }

  /** Matching the content's frame rate when that is seamless, a device's default. */
  @Implementation(minSdk = 31)
  protected int getRefreshRateSwitchingType() {
    return android.hardware.display.DisplayManager.SWITCHING_TYPE_WITHIN_GROUPS;
  }
}
