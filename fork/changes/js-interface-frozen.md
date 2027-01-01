# A frozen JavaScript interface object still takes a page's Proxy

- PR: #179, on thuongtin/apksim
- Why: A large app's web pages freeze the object the app gave with `addJavascriptInterface` and put a Proxy of their own
  in front of it that answers one method with a wrapper. The object had its methods as plain own properties, so after
  the freeze the Proxy's `get` threw a TypeError, the page's bridge never started, and the page stayed empty or its
  buttons (its own back arrow too) did nothing. On a device the methods come from an interceptor and a freeze does not
  fix them.
- Behavior to keep:
  - The object of `addJavascriptInterface` is a Proxy over an object whose prototype has the methods, with Chromium,
    with WebKit and on ART: the methods are own, writable and configurable until the object is frozen or sealed, and are
    never made fixed properties by it.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/web/WebBridge.java`: `PAGE`
    - `runtime/src/main/java/dev/apksim/webview/JsBridge.java`: `HOST`, `script`
    - `art/src/dev/apksim/art/ArtJsBridge.java`: `HOST`, `script`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/WebViewPageTest.kt`: `aFrozenJavascriptInterfaceStillTakesAProxy`
    - `scripts/webview-engine-check.py`: `scripts`; `art/test/dev/apksim/art/WebViewTest.java`
    - `scripts/art-guest-check.py`: the offline WebView list
    - `docs/internals/webview.md`, `docs/internals/browser.md`
  - New files of the fork: none.
- Proof: `python3 scripts/webview-check.py --only tests`, `scripts/webview-engine-check.sh`, and
  `APKSIM_TEST_ART_WEBVIEW=1 python3 scripts/art-check.py`.
- On upstream sync: a new script that defines an `addJavascriptInterface` object gives it through the same Proxy, not
  as an object with the methods as its own properties.
- Depends on: none.
