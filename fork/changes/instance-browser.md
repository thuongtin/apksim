# Each instance has its own browser for links and sign-ins

- PR: #8
- Why: web links, Custom Tabs and sign-in pages opened in the Mac's own browser, so all instances shared one set of
  cookies and one network address, and an https App Link could not come back to the app.
- Behavior to keep:
  - An http(s) link, a Custom Tab and a sign-in page of an app open in a browser window of that instance, with a profile
    of its own in `browser/<package>/<slot>/` of the state folder. Two instances share no cookie, and a restart keeps them.
  - A redirect to a custom scheme or an https address that an intent filter of the app matches comes back to the app, and
    closes the page. The app checks its own state and PKCE. No address with a code or a token goes to the log.
  - `InstanceBrowser.open(url, redirects, callback)` answers once: the redirect, cancelled, or unavailable with a reason.
  - With `APKSIM_BROWSER_PROXY` every connection of the browser goes through that proxy, names, WebRTC and QUIC too. With
    the proxy down the page is an error; nothing goes out directly. A value that is no proxy opens no page. A warm launch
    and a restart keep the setting.
  - The app cannot read `browser/` of the state folder, and the browser's own sandbox is on.
  - Until the engine is installed links open in the Mac's own browser, as upstream's do. A link of a session in a browser
    tab goes to that tab, also one that is opened before the tab is there.
  - A page stays when it goes from one address to another that the same activity takes on the same host.
  - A page's downloads are not saved.
  - A frame stream (`stream`, `serve`) shows what comes after a page: the app that a redirect goes back to, and with
    `--launcher` the watch's own face.
  - The software keyboard is not over a page, and is there again when a redirect goes back to the activity that had it.
  - An app whose last activity has ended stays while its page is open, and leaves when that is closed.
  - Under `--no-network` and in a beamed instance the app cannot start the browser's helper.
  - Under `--no-network` a link, a sign-in page and a mail address open nothing, not the Mac's own browser either, and the
    log says so. A tab that watches the instance still gets its links. The sandbox refuses the app itself the same:
    LaunchServices, the sign-in sheet's service and background downloads.
  - `apksim instance delete` removes what that instance's browser kept, after the browser has closed.
  - No app reaches the browser of another instance through its socket in the temp folder.
  - One launch's `APKSIM_BROWSER_PROXY` does not reach the next launch.
  - The engine is downloaded only by `apksim browser install`, checked against `scripts/browser-engine.tsv`, and is not in
    a release.
- Touches:
  - Upstream files changed:
    - `apksim`: the `browser` command, `-Dapksim.browser.proxy` and its place in the list of options that allow a warm
      launch, `--spawn-standby` (drops the proxy), and the sandbox profile's rules for `browser/`, `apksim-browser`, the
      state folder's Mach name, `lsopen`, two services under `NO_NET`, and Chrome for Testing's temp folder
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: `openOnHost` and what it asks first,
      and `hide`, where a page may be behind the watch's own screens
    - `runtime/src/main/java/dev/apksim/Host.java`: `openOnHost` of `controls`, *Back* and clicks behind a page, and the
      exit with no activity left
    - `runtime/src/main/java/dev/apksim/HostLinks.java`: `forTab`
    - `runtime/src/main/java/dev/apksim/ActivityResults.java`: a link opened for a result
    - `runtime/src/main/java/dev/apksim/Exits.java`: a comment
    - `runtime/src/main/java/dev/apksim/InstallState.java`: a comment
    - `runtime/src/main/java/dev/apksim/serve/Session.java`: `-Dapksim.linksToTab` for a tab's instance
    - `scripts/build-native.sh`: builds `apksim-browser`
    - `scripts/package-release.sh`: the helper and the scripts in a release
    - `scripts/check-sandbox-writes.sh`: `browser/` is closed to the app
    - `scripts/no-network-probe.c`: `browser`, `may` and `mach`
    - `scripts/check-no-network.sh`: `OUTSIDE` and `browser-socket`
    - `scripts/ctl.py`: `erase` takes the browser's profile too
    - `packaging/homebrew/apksim.rb`: `zap` removes `~/.apksim-browsers`
    - `AGENTS.md`: the line for `browser.md`
    - `THIRD-PARTY-NOTICES.md`, `licenses/components.tsv`: the engine's licence
    - `docs/internals/host.md`: the exit with no activity left
    - `docs/internals/launch.md`: `APKSIM_BROWSER_PROXY`
    - `docs/internals/mac-window.md`: links
    - `docs/internals/native.md`: `browser.m`
    - `docs/internals/network.md`: "What `--no-network` holds"
    - `docs/internals/scripts-docs-ci.md`: `browser-check.sh`
    - `website/pages/limitations.md`: links
    - `website/pages/simulator-window.md`: "Links and sign-ins"
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/InstanceBrowser.java`
    - `native/browser.m`
    - `scripts/browser.sh`
    - `scripts/browser-engine.tsv`
    - `scripts/browser-check.sh`
    - `scripts/browser-check.py`
    - `testapks/browser-fixture/AndroidManifest.xml`
    - `testapks/browser-fixture/Main.java`
    - `testapks/browser-fixture/Do.java`
    - `testapks/browser-fixture/Back.java`
    - `docs/internals/browser.md`
    - `website/assets/showcase/instance-browser.webp`
- Proof: on a Mac, after `scripts/build.sh`, `scripts/build-native.sh` and `./apksim browser install window`:

  ```bash
  scripts/browser-check.sh
  scripts/check-sandbox-writes.sh
  scripts/check-no-network.sh
  python3 -B scripts/instance-check.py
  ```
- On upstream sync: a new way upstream opens a web address (`grep -rn 'usr/bin/open\|ASWebAuthenticationSession'
  runtime/src native`) has to go through `DeviceControls.openOnHost`. In the launcher keep both sides: the options that
  allow a warm launch are one list, and the `(deny ... browser ...)` rules stand after the rule that allows the state
  folder and after the one that allows a Maestro run's translated classes (`MAESTRO_REAL`, upstream abd97256), and those
  for the temp folder after every rule that allows Unix sockets. Drop this change when upstream gives each instance a browser profile and a proxy of its own and the proof passes.
- Depends on: `no-network-loopback-only.md`: the helper runs outside the app's sandbox, so its rule must stay off there;
  `instance-command.md`: its `instance.py` deletes the browser's folder with the slot
