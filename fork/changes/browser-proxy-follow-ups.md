# A browser proxy at an IPv6 address works, and the manager says what a proxy does not cover

- PR: #108
- Why: with `APKSIM_BROWSER_PROXY=http://[::1]:PORT` every page of the browser window and of WebViews failed, because the
  helper excluded the bracketed address from its rule against DNS, and Chromium compares it without brackets. No request
  went around the proxy. And the manager dropped the line of `instance start` that says the app's own connections do not use
  the proxy.
- Behavior to keep:
  - A proxy at an IPv6 address works in the browser window and in WebViews, however the address is written. With the proxy
    down nothing is fetched.
  - Brackets around anything but an IPv6 address are refused.
  - `instance start --json` has `"browserProxy": true` for each instance it opened with the variable, and never otherwise.
    The address is not in it.
  - The manager then shows one floating notice for each time somebody opens instances, not one for each part of its queue.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `native/browser.m`: `bareHost`, used by `proxyFlags` and by the engine's sandbox to tell a proxy on this Mac
    - `scripts/instance.py`: `browserProxy` in the answers of `start --json`
    - `manager/Sources/ApksimManager/Store.swift`: `saidProxy`
    - `manager/Sources/ManagerCore/Rows.swift`: `Outcome.browserProxy`
- Proof: the first two run anywhere; the others need a Mac with `apksim browser install`, and use the real helper with a proxy
  on `::1`:

  ```bash
  python3 -B scripts/instance-check.py
  (cd manager && swift test)
  scripts/browser-check.sh
  scripts/webview-engine-check.sh
  ```
- On upstream sync: nothing of upstream's changed. When Chromium's `--host-resolver-rules` takes brackets, `bareHost` in
  `native/browser.m` can go.
- Depends on: `instance-browser-proxy.md`, `instance-browser.md`, `webview-engine.md`, `manager-notices.md`
