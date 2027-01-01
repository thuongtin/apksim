# A provider the app put in WebViewFactory makes its WebViews

- PR: #178, on thuongtin/apksim
- Why: A large app writes its own provider into `WebViewFactory.sProviderInstance` at startup, to stand in front of every
  WebView's client. The shadows never read the field, so the app took its hook for installed while no view went through
  it: its bridge then refused every call from its web pages without an error (rows that did nothing, a list that never
  came).
- Behavior to keep:
  - `WebViewFactory.getProvider()` answers a non-null `sProviderInstance` before making a provider, and writes the one
    it makes there, with Chromium and with WebKit. The field is kept over the tests of one run.
  - A WebView whose `WebViewProvider` is the app's wrapper still works: its page, `addJavascriptInterface`, a window the
    page opens, and androidx.webkit's `createWebView`.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/web/WebShadows.java`, `runtime/src/main/java/dev/apksim/webview/WebViewShadows.java`: `getProvider`
    - `runtime/src/main/java/dev/apksim/web/WebViewImpl.java`: `pageOf`
    - `runtime/src/main/java/dev/apksim/webview/SimWebView.java`: `of`; `SupportLibGlue.java`: `createWebView`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/WebViewInterceptTest.kt`: `theProviderAnAppPutInTheFactoryMakesItsWebViews`
    - `testapks/webview-fixture/Main.java`: `hook`; `scripts/webview-engine-check.py`: `strict`
    - `docs/internals/browser.md`, `docs/internals/webview.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/AppsWebViewProvider.java`
- Proof: `scripts/webview-engine-check.sh` and `python3 scripts/webview-check.py --only tests`.
- On upstream sync: a new factory shadow, or a new cast of `WebView.getWebViewProvider()` to apksim's own class, goes
  through `AppsWebViewProvider.orElse` and the view delegate.
- Depends on: none.
