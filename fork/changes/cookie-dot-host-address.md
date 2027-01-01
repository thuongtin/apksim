# A cookie address whose host starts with a dot is the domain

- PR: #0, on thuongtin/apksim (a placeholder: the branch has no pull request yet, put its number here)
- Why: An app that signs in through its own network library copied the session to its other domains with
  `CookieManager.setCookie("https://.example.com/", ...)`. That was refused, so the web pages of those domains were
  signed out while the rest of the app worked.
- Behavior to keep:
  - `setCookie` with `https://.example.com/` or `.example.com` answers true and makes a cookie of the domain, with a
    `Domain` attribute or without; `getCookie` for a host below the domain has it, in both engines.
  - `getCookie` with such an address gives the domain's cookies, not those of the one host.
  - Chromium has such a cookie too, set before it starts or while it runs.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/ShadowSimCookieManager.java`: `ParsedUrl.dot`, `parseUrl`, `storeCookie`, `getCookie`
    - `art/kit/src/android/webkit/CookieManager.java`: `Address.dot`, `address`, `put`, `getCookie`
    - `art/res/dev/apksim/art/kit.dex`, `art/kit/kit.sha256`: rebuilt
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/CookieManagerTest.kt`: `aHostWithADotBeforeItIsTheDomain`
    - `scripts/art-guest-check.py`: the test's name in "Guest cookie storage"
    - `scripts/webview-engine-check.py`: `cookie_rules`
    - `docs/internals/network.md`, `docs/internals/webview.md`
  - New files of the fork: none
- Proof: `scripts/webview-engine-check.sh`, `python3 scripts/art-guest-check.py --webview`, and `CookieManagerTest` of the
  test app with `./apksim --instrument`
- On upstream sync: keep the dot flag in both parsers until upstream takes these addresses and the test passes there.
