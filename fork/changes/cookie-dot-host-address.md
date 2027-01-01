# A cookie address whose host starts with a dot is the domain

- PR: #177, on thuongtin/apksim
- Why: An app that signs in through its own network library copied the session to its other domains with
  `CookieManager.setCookie("https://.example.com/", ...)`. That was refused, so the web pages of those domains were
  signed out while the rest of the app worked.
- Behavior to keep:
  - `setCookie` with `https://.example.com/` or `.example.com` answers true and makes a cookie of the domain, with a
    `Domain` attribute or without; `getCookie` for a host below the domain has it, in both engines.
  - `getCookie` with such an address gives the domain's cookies, not those of the one host.
  - Chromium has such a cookie too, set before it starts or while it runs.
  - On WebKit a page of a host below sends such a cookie in its own requests, set before the first WebView or while
    it runs.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/ShadowSimCookieManager.java`: `ParsedUrl.dot`, `parseUrl`, `storeCookie`, `getCookie`
    - `art/kit/src/android/webkit/CookieManager.java`: `Address.dot`, `address`, `put`, `getCookie`
    - `art/res/dev/apksim/art/kit.dex`, `art/kit/kit.sha256`: rebuilt
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/CookieManagerTest.kt`: `aHostWithADotBeforeItIsTheDomain`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/WebViewNetworkTest.kt`: `aDomainAddressCookieIsSentFromAHostBelow`
    - `scripts/art-guest-check.py`: the tests' names in "Guest cookie storage" and "WebView network (cookies and history)"
    - `scripts/webview-engine-check.py`: `cookie_rules`
    - `docs/internals/network.md`, `docs/internals/webview.md`
  - New files of the fork: none
- Proof: `scripts/webview-engine-check.sh`, `python3 scripts/webview-check.py --only web`,
  `python3 scripts/art-guest-check.py --webview` and `--online-webview`, and `CookieManagerTest` of the test app with
  `./apksim --instrument`
- On upstream sync: keep the dot flag in both parsers until upstream takes these addresses and the test passes there.
