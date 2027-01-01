# A WebView's memory and platform, and HttpURLConnection's User-Agent, are the device's

- PR: #183, on thuongtin/apksim
- Why: with every other surface the device's, a page's `navigator.deviceMemory` still said the Mac's 32 GB and `navigator.platform` "MacIntel", and a
  request of the app's `HttpURLConnection` said `Java/24.0.2` on the wire while `http.agent` named the device.
- Behavior to keep:
  - `navigator.platform` is "Linux aarch64" and `navigator.deviceMemory` Chromium's rounding of the device's memory for Android (1 to 8, secure origins only): pages and frames on both
    engines, workers on the Chromium engine only. The header a site asks for it with (`Accept-CH`) stays the engine's:
    a header changed over the protocol takes the `Referer` with it through redirects, to other sites too.
  - A request without a User-Agent says `http.agent` as it is at that moment, on both engines (on the default one, not where the JDK opens the address itself: network.md). An app's own is the only one sent, with `addRequestProperty` too, and an
    app that set none finds none in `getRequestProperties`. On ART that holds for `URL.openStream`, `URL.getContent` and a parser given an address as well.
  - None is set where the app cleared `http.agent` (ART), nor on a connection class of the app's own.
  - On ART `getDate`, `getExpiration`, `getLastModified` and `getContentEncoding` throw nothing offline: 0 or null.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/WebViews.java`, `runtime/src/main/java/dev/apksim/web/WebEngine.java`, `runtime/src/main/java/dev/apksim/web/WebPage.java`,
      `runtime/src/main/java/dev/apksim/webview/PageScripts.java`, `runtime/src/main/java/dev/apksim/webview/Mac.java`,
      `art/src/dev/apksim/webview/Mac.java`, `art/src/dev/apksim/art/Web.java`: `navigator`
    - `runtime/src/main/java/dev/apksim/net/Net.java`, `runtime/src/main/java/dev/apksim/net/OfflineConnection.java`,
      `art/src/dev/apksim/art/GuestNet.java`, `art/src/dev/apksim/art/GuestDocuments.java`: the User-Agent
    - `scripts/check-device-identity.py`, `scripts/webview-engine-check.py`, `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`
    - `website/pages/limitations.md`, `docs/internals/`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/net/HttpAgent.java`
- Proof: after `scripts/build.sh`, `scripts/build-art.sh` and `(cd testapks/composeapp && ./gradlew :app:assembleDebug)`:

  ```bash
  python3 scripts/check-device-identity.py --defaults-only
  scripts/webview-engine-check.sh   # shared and service workers, and the Referer over redirects
  ```
- On upstream sync: a new JDK may not have the field `HttpAgent` writes: the value then becomes a request property, and the
  check fails at `own`, where an app's `addRequestProperty` sends two.
- Depends on: `default-device.md`
