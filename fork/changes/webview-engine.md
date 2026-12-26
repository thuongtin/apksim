# An app's WebViews show pages, in the instance's own headless Chromium

- PR: #11
- Why: a WebView had no engine. Pages stayed blank and `WebViewClient` was never called, so sign-ins and screens made of
  web pages could not be used.
- Behavior to keep:
  - On a Mac with `apksim browser install webview` done, `loadUrl`, `loadData`, `loadDataWithBaseURL` and `postUrl` show
    the page in the view, and touch, scrolling, typing and history work on it.
  - `WebViewClient`, `WebChromeClient`, `shouldInterceptRequest`, `shouldOverrideUrlLoading`, `evaluateJavascript` and
    `addJavascriptInterface` (synchronous, both ways) are called as on Android, from what the engine reports.
  - The engine starts with the first page and not before. An app without a page has no engine process.
  - One engine a process, chosen in `WebViews.webKit`. A running instance's is this Chromium, and nothing goes over to the Mac's
    WebKit by itself. An `--instrument` run, which has no slot, uses upstream's WebKit (`dev.apksim.webview`, 1245), and so
    does `-Dapksim.webview=webkit`. On Linux, which has no Chromium of the instance's, a running instance uses
    upstream's WebKitGTK where `libwebview.so` was built.
  - `WebView.getWebViewClassLoader` and `getSafeBrowsingPrivacyPolicyUrl` are not null with either engine, so also in a test
    run and a Linux running instance, with the same androidx.webkit settings bridge in each. The sync to ee445fba9 replaces the old
    inert tracing and worker settings classes with upstream's per-test controllers. They do not start a page or change routing.
    With `APKSIM_BROWSER_PROXY` WebKit never starts: its processes are outside the
    launcher's sandbox, and its WebRTC went past a proxy (docs/internals/browser.md).
  - Without an engine (not installed, a Linux without `libwebview.so`, `--no-network`, a test run with a proxy) the view says why and the app gets
    `onReceivedError`. No callback claims a page that did not load.
  - With `--no-network` no engine starts, from a standby either, and the app cannot start one that gets out: not to
    loopback, not by DNS and not by WebRTC. The error names the option.
  - A page the app gave as text is shown again by reload, back and forward, whatever its size, also when another load had
    the same address. The headers of a `loadUrl` go with its address, `Referer` with the one load.
  - `CookieManager` and the pages share one store. It is apart from the store of the instance's browser window, and both
    are apart from other instances'. Cookies and web storage outlive a restart; `--fresh` clears them.
    An app sees the partitioned cookies of the address's own site, not those the host has in other sites' pages.
    `removeSessionCookies` leaves the other cookies, and what pages set meanwhile, alone.
  - `WebStorage` clears the storage of frames too, also when no WebView is left to do it: the next page does it first.
    What an open page stores after that goes with the next clearing. `clearCache` works through a view without a page.
  - `LOAD_CACHE_ONLY` and `setBlockNetworkLoads(true)` ask no site for anything: what is not in the cache is an error.
  - An exception thrown in the app's `shouldInterceptRequest` ends the app, as on a device.
  - What a keyboard deletes around the selection leaves the selection, and keys, text and edits arrive in their order.
  - With `APKSIM_BROWSER_PROXY` everything a page does goes through that proxy (the address, a `postUrl` body, a load's own
    headers, pictures, scripts, `fetch`, frames, a download's bytes), and a dead proxy is an error page and no request.
  - The engine's own sandbox is on, and the app cannot read its profile.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: `BASE_SHADOWS` rows of `android.webkit`, and the reset between tests
    - `runtime/src/main/java/dev/apksim/ShadowKnownGaps.java`: `ShadowAnnouncedWebView` is gone, `WebShadows` says it
    - `runtime/src/main/java/dev/apksim/KnownGaps.java`: the words for `webview`
    - `runtime/src/main/java/dev/apksim/ShadowSimCookieManager.java`: `Pages`, which both engines implement, `Cookie.partition` and its column
      in the file, and `refresh` before the list is used
    - `runtime/src/main/java/dev/apksim/InstallState.java`: the comment of `standInWebView`. The package goes through upstream's
      `webviewupdate` service, and `WebShadows` reads it from there
    - `runtime/src/main/java/dev/apksim/WebViewUpdateService.java`: its comment, and the package with its signer (13), as
      `WebShadows` has it: WebViewFactory compares the two
    - `runtime/src/main/java/dev/apksim/Host.java`: what `settle` waits for, and `WebViews.exit`
    - `runtime/src/main/java/dev/apksim/Crashes.java`: `WebViews.exit`
    - `runtime/src/main/java/dev/apksim/Exits.java`: `WebViews.exit`
    - `runtime/src/main/java/dev/apksim/Restarts.java`: `WebViews.exit`
    - `runtime/src/main/java/dev/apksim/Standby.java`: `WebViews.exit`
    - `scripts/build-native.sh`: `apksim-browser`
    - `scripts/known-gaps-check.py`: `webview` is `partial`, and the launches are with `--no-network`
    - `scripts/subsystem-audit.py`: the `webview` row
    - `docs/exit-statuses.md`: WebView pages without an engine
    - `docs/public-roadmap.md`: "WebView pages"
    - `docs/internals/control-commands.md`: `gaps`
    - `docs/internals/instrumentation-tests.md`: the WebView package
    - `docs/internals/network.md`: cookies
    - `docs/internals/robolectric-overrides.md`: when the WebView gap is said
    - `docs/internals/scripts-docs-ci.md`: `webview-engine-check.sh`
    - `docs/internals/test-app.md`: `webview-fixture`
    - `website/pages/limitations.md`: "WebView pages"
    - `website/pages/simulator-window.md`: what the proxy covers
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/WebViews.java`
    - `runtime/src/main/java/dev/apksim/web/WebBridge.java`
    - `runtime/src/main/java/dev/apksim/web/WebCookies.java`
    - `runtime/src/main/java/dev/apksim/web/WebEngine.java`
    - `runtime/src/main/java/dev/apksim/web/WebErrors.java`
    - `runtime/src/main/java/dev/apksim/web/WebInput.java`
    - `runtime/src/main/java/dev/apksim/web/WebKeys.java`
    - `runtime/src/main/java/dev/apksim/web/WebPage.java`
    - `runtime/src/main/java/dev/apksim/web/WebPageSettings.java`
    - `runtime/src/main/java/dev/apksim/web/WebProvider.java`
    - `runtime/src/main/java/dev/apksim/web/WebRequest.java`
    - `runtime/src/main/java/dev/apksim/web/WebScripts.java`
    - `runtime/src/main/java/dev/apksim/web/WebServices.java`
    - `runtime/src/main/java/dev/apksim/web/WebShadows.java`
    - `runtime/src/main/java/dev/apksim/web/WebSurface.java`
    - `runtime/src/main/java/dev/apksim/web/WebViewImpl.java`
    - `scripts/webview-engine-check.sh`
    - `scripts/webview-engine-check.py`
    - `testapks/webview-fixture/AndroidManifest.xml`
    - `testapks/webview-fixture/Main.java`
    - `website/assets/showcase/webview.webp`
- Proof: on a Mac, after `scripts/build.sh`, `scripts/build-native.sh` and `./apksim browser install webview`:

  ```bash
  scripts/webview-engine-check.sh
  scripts/known-gaps-check.py
  scripts/subsystem-audit-check.py
  scripts/stub-census.sh
  ```
- On upstream sync: an Android or Robolectric upgrade can add methods to `WebViewProvider` and its delegates: javac names
  them in `WebViewImpl.java`. When upstream changes `ShadowKnownGaps.ShadowAnnouncedWebView` or the `webview` words, keep
  this side. A new way for the process to end needs `WebViews.exit()`. Drop this change when upstream's engine
  keeps the statements above. At 6a49ce03 it does not: it has `shouldInterceptRequest` now (`net/PageProxy.java`
  reads the requests), but still no `APKSIM_BROWSER_PROXY`, no dialogs of pages, web storage gone with the process, and
  WebKit's processes outside the sandbox. At e325e7cb upstream added a Linux engine (WebKitGTK, 1428): taken, through
  `WebViews.webKit` (`hasWebKit`).
- Depends on: `instance-browser.md`, whose files it changes further: the `webview` command in `native/browser.m`, either
  engine in `InstanceBrowser.java`, the second engine in `scripts/browser.sh` and `scripts/browser-engine.tsv`, and
  "WebView" in `docs/internals/browser.md`
