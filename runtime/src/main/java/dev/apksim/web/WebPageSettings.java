package dev.apksim.web;

import org.robolectric.fakes.RoboWebSettings;

/** A WebView's settings: Robolectric's fields with a device's defaults. The page reads them; CHANGED says when to. */
final class WebPageSettings extends RoboWebSettings {
  /** What a WebView says without a word of the app's (WebViewAgent), not the engine's own. */
  private final String defaultUserAgent;
  /** Null while the constructor below runs. */
  private Runnable changed;
  private String userAgent;
  private boolean offscreenPreRaster;
  private boolean safeBrowsing = true;
  private int disabledMenuItems;

  WebPageSettings(Runnable changed, int targetSdk, String defaultUserAgent) {
    this.defaultUserAgent = defaultUserAgent;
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
    return userAgent == null ? defaultUserAgent : userAgent;
  }

  /** Whether it is still the device's WebView that speaks: an app that only adds its name to the default leaves it so. */
  synchronized boolean saysWebView() {
    return getUserAgentString().contains(defaultUserAgent);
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
