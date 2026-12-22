package dev.apksim.web;

import org.robolectric.fakes.RoboWebSettings;

/** A WebView's settings: Robolectric's fields with a device's defaults. The page reads them; CHANGED says when to. */
final class WebPageSettings extends RoboWebSettings {
  /** The engine in scripts/browser-engine.tsv (scripts/webview-check.sh compares): asked for before an engine runs. */
  static final String ENGINE = "159.0.8154.112";
  /** The engine's own, unchanged: a site is told what it talks to (docs/internals/browser.md). */
  static final String USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko)"
      + " HeadlessChrome/" + ENGINE + " Safari/537.36";

  /** Null while the constructor below runs. */
  private Runnable changed;
  private String userAgent;
  private boolean offscreenPreRaster;
  private boolean safeBrowsing = true;
  private int disabledMenuItems;

  WebPageSettings(Runnable changed, int targetSdk) {
    super.setNeedInitialFocus(true);
    super.setLayoutAlgorithm(LayoutAlgorithm.NARROW_COLUMNS);
    super.setAllowFileAccess(targetSdk < 30);
    super.setAllowFileAccessFromFileURLs(false);
    super.setAllowUniversalAccessFromFileURLs(false);
    super.setBuiltInZoomControls(false);
    super.setGeolocationEnabled(true);
    super.setLoadsImagesAutomatically(true);
    super.setDisplayZoomControls(true);
    super.setDefaultFontSize(16);
    super.setDefaultFixedFontSize(13);
    super.setMinimumFontSize(8);
    super.setMinimumLogicalFontSize(8);
    super.setStandardFontFamily("sans-serif");
    super.setSansSerifFontFamily("sans-serif");
    super.setSerifFontFamily("serif");
    super.setFixedFontFamily("monospace");
    super.setCursiveFontFamily("cursive");
    super.setFantasyFontFamily("fantasy");
    super.setCacheMode(LOAD_DEFAULT);
    super.setMixedContentMode(MIXED_CONTENT_NEVER_ALLOW);
    this.changed = changed;
  }

  private void changed() {
    if (changed != null) changed.run();
  }

  @Override
  public synchronized void setJavaScriptEnabled(boolean on) {
    super.setJavaScriptEnabled(on);
    changed();
  }

  @Override
  public synchronized void setUserAgentString(String ua) {
    userAgent = ua == null || ua.isEmpty() ? null : ua;
    changed();
  }

  @Override
  public synchronized String getUserAgentString() {
    return userAgent == null ? USER_AGENT : userAgent;
  }

  /** What the app set, or null. */
  synchronized String ownUserAgent() {
    return USER_AGENT.equals(userAgent) ? null : userAgent;
  }

  @Override
  public synchronized void setDomStorageEnabled(boolean on) {
    super.setDomStorageEnabled(on);
    changed();
  }

  @Override
  public void setUseWideViewPort(boolean on) {
    super.setUseWideViewPort(on);
    changed();
  }

  @Override
  public void setCacheMode(int mode) {
    super.setCacheMode(mode);
    changed();
  }

  @Override
  public void setBlockNetworkLoads(boolean block) {
    super.setBlockNetworkLoads(block);
    changed();
  }

  @Override
  public synchronized void setDefaultFontSize(int size) {
    super.setDefaultFontSize(size);
    changed();
  }

  @Override
  public synchronized void setDefaultFixedFontSize(int size) {
    super.setDefaultFixedFontSize(size);
    changed();
  }

  @Override
  public void setMediaPlaybackRequiresUserGesture(boolean on) {
    super.setMediaPlaybackRequiresUserGesture(on);
    changed();
  }

  @Override
  public void setOffscreenPreRaster(boolean on) {
    offscreenPreRaster = on;
  }

  @Override
  public boolean getOffscreenPreRaster() {
    return offscreenPreRaster;
  }

  @Override
  public void setSafeBrowsingEnabled(boolean on) {
    safeBrowsing = on;
  }

  @Override
  public boolean getSafeBrowsingEnabled() {
    return safeBrowsing;
  }

  @Override
  public void setDisabledActionModeMenuItems(int items) {
    disabledMenuItems = items;
  }

  @Override
  public int getDisabledActionModeMenuItems() {
    return disabledMenuItems;
  }
}
