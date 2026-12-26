# A saved instance never opens without the browser proxy it was given

- PR: #106, on thuongtin/apksim
- Why: `APKSIM_BROWSER_PROXY=... apksim instance start ID` dropped the variable and said nothing, so the browser window and
  the WebView pages used the Mac's own connection, which the documentation says cannot happen.
- Behavior to keep:
  - `start` hands the variable to that launch of an instance that apksim runs. The browser window and WebView pages go
    through the proxy, and with the proxy down there is no request around it.
  - It stays when the app is started over in the same launch, cold or from a standby. The next `start` without the variable has
    none.
  - `start` refuses a value that is no proxy's address, and an Android emulator instance, before anything of the instance
    is touched. An empty value is none. An instance with a proxy of its own is refused as before.
  - A `start` that used it says that the app's own connections do not go through the proxy.
  - The value is not in a message, in `instance.json` or in the instance's log.
- Touches:
  - Upstream files changed:
    - `website/pages/simulator-window.md`: the line on `APKSIM_BROWSER_PROXY`
  - New files of the fork: none
- Proof: the first two have stand-ins; the others need a Mac with `apksim browser install`, and use a proxy of their own on
  loopback:

  ```bash
  python3 -B scripts/instance-check.py
  python3 -B scripts/android-emulator-check.py
  scripts/browser-check.sh
  scripts/webview-engine-check.sh
  ```
- On upstream sync: a new way to open a saved instance has to go through `browser_proxy` in `scripts/instance.py`. When
  `proxyFlags` in `native/browser.m` takes less than it did, `PROXY_ADDRESS` and `proxy_host` follow. Droppable when an instance's own proxy
  covers its browser and WebViews, and the variable is gone.
- Depends on: `instance-command.md`, `instance-browser.md`, `webview-engine.md`, `instance-android-emulator.md`
