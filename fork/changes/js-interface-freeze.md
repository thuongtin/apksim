# A JavaScript interface object refuses a freeze and takes a page's Proxy

- PR: #179, on thuongtin/apksim
- Why: A large app's web pages freeze the object the app gave with `addJavascriptInterface` and put a Proxy of their own
  in front of it that answers one method with a wrapper. The object had its methods as plain own properties, so the
  freeze worked, the Proxy's `get` threw a TypeError, the page's bridge never started, and the page stayed empty or its
  buttons (its own back arrow too) did nothing. On a device (measured on an emulator, API 36, WebView 133) the methods
  come from a named interceptor: `Object.freeze`, `seal` and `preventExtensions` throw a TypeError and the object stays
  open with its methods, which no assignment, define, delete or new prototype replaces.
- Behavior to keep:
  - The object of `addJavascriptInterface` is a Proxy that answers the methods itself, with Chromium, with WebKit and on
    ART: `Object.freeze`, `seal` and `preventExtensions` throw, `Reflect.preventExtensions` answers false, the methods
    stay own, writable, enumerable and configurable to look at, and nothing a page does replaces or removes one.
  - The Proxy's handler and descriptors have no prototype, and its list of keys is built with defines.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/web/WebBridge.java`: `PAGE`
    - `runtime/src/main/java/dev/apksim/webview/JsBridge.java`: `HOST`, `script`
    - `art/src/dev/apksim/art/ArtJsBridge.java`: `HOST`, `script`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/WebViewPageTest.kt`: `aJavascriptInterfaceRefusesAFreezeAndTakesAProxy`
    - `scripts/webview-engine-check.py`: `scripts`; `art/test/dev/apksim/art/WebViewTest.java`
    - `scripts/art-guest-check.py`: the offline WebView list
    - `docs/internals/webview.md`, `docs/internals/browser.md`
  - New files of the fork: none.
- Proof: `python3 scripts/webview-check.py --only tests`, `scripts/webview-engine-check.sh`,
  `python3 scripts/art-guest-check.py --webview`, and `APKSIM_TEST_ART_WEBVIEW=1 python3 scripts/art-check.py`.
- On upstream sync: a new script that defines an `addJavascriptInterface` object gives it through the same Proxy, not
  as an object with the methods as its own properties.
- Depends on: none.
