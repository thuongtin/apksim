# An instance's own browser

Agent reference notes (AGENTS.md has the index). What an Android phone shows in Chrome (a link that leaves the app, a
Custom Tab, a sign-in page) opens in a real browser window that belongs to one instance: its cookies, storage and
proxy are that instance's alone. Before, every instance shared the Mac's default browser.

`apksim browser install` downloads the engine once (`scripts/browser.sh`; 202 MB, 378 MB unpacked). Without it links go
to the Mac's browser as before, with a stderr line that says so. Issues 336 and 436 are the history of sign-ins.

## The engine, and why

Decided 2026-12-22 on small programs run on macOS 27.2 (M-series, 30 cores, 96 GB). "Measured" is what those runs
showed; the rest is from documentation and is marked.

| | Chrome for Testing 159, own process | WKWebView |
|---|---|---|
| Cookies and storage per slot | `--user-data-dir` in the state folder, one per slot (measured: two instances, kept over a restart) | `WKWebsiteDataStore` by identifier (documented), in the host process's own Library folder, not the slot's |
| Everything through a proxy | Yes, with "Proxy" below: HTTP, WebSocket, WebRTC, DNS; a dead proxy gives an error page (measured) | **No.** With `proxyConfigurations` set, HTTP and WebSocket went through it and WebRTC did not: 5 UDP packets and 1 TCP connection reached the test's STUN and TURN traps directly (measured) |
| Seeing http(s) requests and redirects | DevTools protocol (`Fetch`, `Page`) | No public way to intercept http(s) loads (documented) |
| The browser's sandbox | On; it cannot start inside another seatbelt, see "Outside the app's sandbox" | On, in the system's processes |
| Size | 202 MB to download, only when asked for | None |
| Licence | Chromium's (BSD and others) plus Google's terms for Chrome for Testing: the user downloads it from Google, apksim ships none of it | Part of macOS |

WKWebView lost on the proxy: a WebRTC connection past it gives away the address the proxy is there to hide, and nothing in the
public API turns that off. Chrome for Testing is a whole browser, with its own window and address bar,
which is what a sign-in page expects. A WebView *inside* an app needs a picture of the page, not a window; it
is not built here (issue 903), and the plan is `chrome-headless-shell` of the same version: measured at 91 MB and 4
processes for one instance (979 MB for ten), against 165 to 517 MB for the whole browser.

The version is pinned with its SHA-256 in `scripts/browser-engine.tsv`; `build-native.sh` compiles the folder and
program names into the helper. To move to a newer one, change the row, rebuild, and run `scripts/browser-check.sh`.
Chrome for Testing does not update itself, so an old pin is a browser with known holes: move it with each release.

## What opens there

`DeviceControls.openOnHost` sends http(s) links there (`mailto` still goes to the Mac). While the page is open the app
is stopped behind it (`hide("browser")`, at once, so the activity below one that finishes after opening the link does
not resume), and the window says a page is open: a click brings the browser to the front, Back closes the page.
`startActivityForResult` with a link gets RESULT_CANCELED when the page closes, as from Chrome (`ActivityResults`).
`InstallState`'s stand-in Chrome still answers the package queries that Custom Tabs and OAuth libraries make.

**Coming back.** The helper stops a navigation to an address that one of the app's VIEW/BROWSABLE filters may take
(custom schemes, `intent:`, `android-app:`, and http(s) hosts), asks the runtime, and either closes the page and hands
over the address (`take`) or lets it go on (`pass`). So an https App Link comes back too, which the Mac's
`ASWebAuthenticationSession` cannot do (issue 436). Only the main frame's navigations count. App Link verification
(`assetlinks.json`) is not checked: every filter of the app counts as verified. The page that opened a link does not
return at once to the same app: the first request is loaded, not matched (told by its order, since the browser writes an
address its own way: `https://Host:443` becomes `https://host/`). Nor does a page go to the app from an address on the same
host that the same activity takes too (`takesFromBrowser`): the user is on that site in the browser, and Chrome stays there
(`ExternalNavigationHandler.shouldStayWithinHost`). A redirect brings the app to the front whatever hid it meanwhile (`home`, `lock`). `state`, PKCE and the code are
the app's to check: nothing here reads or changes them. A web address comes back with its fragment, which the protocol
reports beside it (`urlFragment`), and a filter's host that starts with `*` stands for any beginning, as in
`IntentFilter`. An app whose every activity has finished runs on while its page is open, as a phone keeps the process
behind Chrome (a sign-in's state is in its memory), and ends `Exits.LINGER_MS` after the page.

**Which browser when.** No engine: the Mac's (`ASWebAuthenticationSession` for a custom-scheme sign-in, else `open`),
with a line saying the cookies are shared. `apksim serve`: the watching tab, as before, from its
start (`apksim.linksToTab`): a link opened before the tab watches waits for it (`HostLinks`). The tab's user opens it in their own
browser, so not through `APKSIM_BROWSER_PROXY`. A beamed instance: a sign-in goes to the tab and other links to the Mac's
browser, as upstream has it (docs/beam.md). A proxy
set and no engine: the link is **not** opened, as the Mac's browser would go around it. Headless, with nobody watching: a
headless browser, for the checks.

**`--no-network`.** Neither this browser nor the Mac's, for a link, a sign-in or a `mailto:`: each is a program outside the app's
sandbox, with the network (upstream opened the Mac's). stderr says `link not opened: --no-network ...`, a link
opened for a result is cancelled, and a tab that watches the instance still gets its links. The sandbox holds the same against
an app that tries by itself (network.md "What `--no-network` holds").

`InstanceBrowser.open(url, redirects, callback)` is the same for the runtime's own use (a sign-in button drawn by
apksim): shows a page and answers once, with the redirect, cancelled, or unavailable and why.

**No address is logged.** stderr gets scheme and host of what was opened and the scheme of what came back, never a path or
query: they carry codes and tokens. `browser-check.sh` greps the logs for its own code.

## Outside the app's sandbox

Chromium's sandbox is a seatbelt, and one cannot start inside another (`sandbox_init: Operation not permitted`,
measured). The choice was `--no-sandbox` for the browser or starting it outside the app's; it is the second. The
launcher's profile allows one program, `work/runtime/apksim-browser` (`native/browser.m`), to run without the sandbox,
and the program trusts nothing its caller says, since the app shares the JVM that starts it:

- It takes a state folder, package, slot, id and proxy, each checked; the engine's path and flags are its own. The app
  gets neither a DevTools connection nor a page's text or picture; it is asked about an address only when that may be the
  app's own.
- It is signed with the hardened runtime, so `DYLD_INSERT_LIBRARIES` from the app is ignored (measured).
- The state folder is believed only when the caller's own sandbox (`sandbox_check` on the parent process) refuses the Mach name
  `dev.apksim.state:` + its path, which the launcher's profile denies and nobody has. The first version asked what the caller
  may write there; an app could change that answer between two questions by swapping folders.
- A page's downloads are cancelled (`Browser.setDownloadBehavior`): they would land in the user's Downloads, which the app's
  sandbox closes.
- Another instance's engine listens on a socket in the temp folder (Chromium's `SingletonSocket`) and opens what it is sent, with
  its own cookies and network: the profile of every app closes `com.google.chrome.for.testing.*` (measured: it was open).
- `STATE/browser` is closed to every app, for reading and writing (`scripts/check-sandbox-writes.sh`).
- `--no-network` and beamed apps do not get the rule: the browser would be their way out.

Known limits: package, slot, ID, schemes and hosts are the caller's word, since every app's launch has one state folder. So a hostile
app that calls the helper itself can open a page with another package's cookies, headless too, be handed the addresses that page
goes to on hosts it names (a sign-in's code, if the site signs in without asking), and delete that package's profile by naming
another ID. It gets no cookie, page text or picture. A run of an app you do not trust wants an `APKSIM_HOME` of its own. An app
that runs with `--no-sandbox` can read everything anyway.

## Where the cookies are

`STATE/browser/PACKAGE/SLOT/ID/window`. ID is 32 random hex digits in `SLOT.device/browser-profile`: a slot that was emptied
(`--fresh`) or deleted gets a new ID, and what the old one left goes at the next start. `ctl.py erase PKG` removes the package's,
`apksim instance delete ID` the instance's.
The profiles of a slot deleted in another way stay until a browser starts for that slot name. `.lock` keeps two browsers out of one slot.
Session cookies outlive the browser's own exit (`--restore-last-session`), as they do in Chrome on a phone that only
goes to the background. A WebView's cookies are never here, as on Android: its store will be a folder beside `window`.

The browser starts with the first page and quits 10 s after the last one closes; it ends with the instance.

## Proxy

`APKSIM_BROWSER_PROXY=http://HOST:PORT` (or `https`, `socks5`) for one launch becomes `-Dapksim.browser.proxy`: one endpoint for
the instance's browser, not kept for the next launch (a standby starts without it). It covers the browser only, not the app's own connections (there is no `--proxy` yet; that option can set the
same property). A value that is not a proxy fails the page instead of opening it without one. No user name or
password in it: an argument is visible to every process.

The flags (`proxyFlags`) and what each stops:

- `--proxy-server`, with `--proxy-bypass-list=<-loopback>`: Chromium otherwise goes to localhost directly.
- `--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE proxy`: no DNS from this Mac; the proxy resolves names. With `socks5`
  too, since Chromium sends it the name.
- `--disable-quic`, and both `--force-webrtc-ip-handling-policy` and `--webrtc-ip-handling-policy=disable_non_proxied_udp`: no UDP
  around it. TURN over TCP goes through the proxy.

Measured with a local proxy, a site, and STUN/TURN traps on loopback: every request, WebSocket and TURN connection was
in the proxy's log and the traps got 0 packets; the same browser without the flags sent them 7 UDP packets and 2 TCP
connections. With the proxy stopped: `ERR_PROXY_CONNECTION_FAILED` and 0 hits on the site. `browser-check.sh` holds the
connections (`lsof` on the browser's processes: TCP to the proxy's address and nowhere else) and the dead proxy. The one
other socket it allows is a UDP `connect` to `[2001:4860:4860::8888]:443`, which `lsof` sometimes catches and Chromium's
own net log has 2 or 3 times: we take it for its IPv6 reachability test, which sends nothing (inferred from Chromium's
source, not from a packet capture).

## Google and automation

Nothing here changes the User-Agent or hides that the browser is driven (what Chromium says about that itself, such as
`navigator.webdriver`, stays). Google's sign-in page loads in the window and shows its
form (checked by eye). Whether it then takes an account is **not known**: none was typed. If it refuses, that is the site's
decision and stays that way.

## Checks

- `scripts/browser-check.sh` (needs the engine; about 25 s; not in CI, whose runners would download it): a forged state folder, OAuth there and
  back for a custom scheme and an https link, two instances with their own cookies, a restart, `--fresh`, a link opened for a
  result, a download, a sign-in that ends after `home`, a site the app takes part of, the proxy, a dead one, a wrong value, the
  launch after it from a standby, and no code in any log. `--no-network`, headless and with a window: no link opens anything; and
  the engine's program started inside that sandbox with its own off, on a page that tries loopback, the Mac's address, its
  `.local` name and STUN: nothing arrives, though all of it does outside. Its site and provider are local.
- `scripts/check-no-network.sh` (CI): the helper refuses under `--no-network` and in a beamed instance.
- `scripts/check-sandbox-writes.sh` (CI): `STATE/browser` closed to the app.
- By hand: `--window background`, two instances side by side.

Not done: Auth Tab's own result contract (androidx.browser 1.9), Custom Tab colours, menus and
`CustomTabsCallback`s, saving downloads and file uploads in the page, the flight recorder replaying what the browser gave back.
