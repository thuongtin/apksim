# An instance's own browser

Agent reference notes (AGENTS.md has the index). What an Android phone shows in Chrome (a link that leaves the app, a
Custom Tab, a sign-in page) opens in a real browser window that belongs to one instance: its cookies, storage and
proxy are that instance's alone. Before, every instance shared the Mac's default browser. The pages of a `WebView` in the
app run in a second engine of the instance's own: "WebView" below.

`apksim browser install` downloads both engines once (`scripts/browser.sh`): the window's 202 MB, 378 MB unpacked, and
WebView's 106 MB, 206 MB unpacked; `install window` or `install webview` for one. Without the first, links go to the Mac's
browser as before, with a stderr line that says so. Issues 336 and 436 are the history of sign-ins.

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
which is what a sign-in page expects. A WebView *inside* an app needs a picture of the page, not a window: that is
`chrome-headless-shell` of the same version, measured on an empty page at 45 MB in 4 processes (467 MB for ten
instances), against 261 MB in 11 (3.5 GB for ten) for the whole browser without a window.

The versions are pinned with their SHA-256 in `scripts/browser-engine.tsv`; `build-native.sh` compiles the folder and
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
launcher's profile allows `work/runtime/apksim-browser` (`native/browser.m`) to run without the sandbox (and
`apksim-open`, below, and nothing else), and the program trusts nothing its caller says, since the app shares the JVM that
starts it:

- It takes a state folder, package, slot, id and proxy, each checked; the engine's path and flags are its own. The app
  gets neither a DevTools connection nor a page's text or picture; it is asked about an address only when that may be the
  app's own.
- It is signed with the hardened runtime, so `DYLD_INSERT_LIBRARIES` from the app is ignored (measured). Without
  System Integrity Protection, as on CI's Macs, the signature alone does not do that: both programs that start outside
  the sandbox also carry a `__RESTRICT` segment (`check-sandbox-open.sh` loads a library into the helper to see).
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

## Handing things to the Mac

`(allow default)` let an app ask macOS to run a program or open a file for it, outside the sandbox: a bait app written
under the state folder and opened through LaunchServices read a made-up secret the profile refuses, in the ordinary and
the beam profile (measured 2026-12-28; `--no-network` already refused it, `launchctl` was already refused). So every
app's profile now denies `lsopen`, `appleevent-send`, `job-creation` and LaunchServices' registration service
(`com.apple.lsd.modifydb`: a sandboxed process could still register an app of its own with `lsregister`, for the Mac to
open later).

What apksim itself hands to the Mac goes through `work/runtime/apksim-open` (`native/open.m`), the second program the
profile lets out, on the same terms as `apksim-browser` (hardened runtime, nothing the caller
says trusted). It has two verbs and no others:

It refuses a start with any variable in the environment (`DeviceControls` starts it with an empty one), because the
frameworks have read the environment by the time the program runs. It does not start itself again with a clean one: the
path it was started by may be a link of the app's, and pointed at another program between the two starts, that program
would run outside the sandbox (reproduced 2026-12-28).

- `url URL`: an `http`, `https` or `mailto` link, no spaces or control characters, no `attach` field in a mail link. It
  is not handed to an app the caller could have written. An app that is root's and not writable by this user (the
  system's) is none it could have, whatever the sandbox says: without System Integrity Protection, as on CI's Macs, the
  profile refuses no write to `/System`, and the helper refused Calculator there (and would have refused Safari).
- `reveal STATE`: selects `STATE/screenshots` in the Finder, `STATE` being the caller's own state folder (checked as for
  the browser), the folder a real one and not a link.

Inside the app's sandbox everything goes to the Mac through `DeviceControls.handToMac`: a link the app opens,
`reveal`, and the experimental Google sign-in's link when the instance has no browser of its own (`/usr/bin/open` does
nothing there, though it starts without an error). It never waits on the calling thread, and a refusal is logged with
the helper's own line. `reveal` sent as a control command is answered when the helper ends, or after 3 s: commands run on
the main thread, where 5 s of waiting is an ANR that ends the app. The menu item, and a command from code already on the
main thread, cannot wait, so only the log says that it failed. `scripts/check-mac-handoff.py` (CI's `startup-gate`)
puts a slow and a refusing stand-in in the helper's place.

Not under `--no-network` or for a beamed app, where it refuses. The sign-in sheet, the file picker, the share menu and the
app shells do not go through it. `scripts/check-sandbox-open.sh` (CI's Mac jobs) has the bait, in all three profiles, and
the helper's refusals.

Not done: a local daemon that runs commands for whoever reaches its Unix socket (a terminal multiplexer, a container
engine) is still reachable by an app with a network; an Apple event was not sent to see what macOS's own consent prompt
would have added.

## Where the cookies are

`STATE/browser/PACKAGE/SLOT/ID/window`. ID is 32 random hex digits in `SLOT.device/browser-profile`: a slot that was emptied
(`--fresh`) or deleted gets a new ID, and what the old one left goes at the next start. `ctl.py erase PKG` removes the package's,
`apksim instance delete ID` the instance's.
The profiles of a slot deleted in another way stay until a browser starts for that slot name. `.lock` keeps two browsers out of one slot.
Session cookies outlive the browser's own exit (`--restore-last-session`), as they do in Chrome on a phone that only
goes to the background. A WebView's cookies are never here, as on Android: its store is the folder beside it, `webview`.

The browser starts with the first page and quits 10 s after the last one closes; it ends with the instance.

## WebView

`dev.apksim.web` is the provider behind the framework's own `android.webkit` classes (issues 903, 916): `WebProvider` in
place of Chromium's `WebViewChromiumFactoryProvider`, one `WebViewImpl` and `WebPage` per view, `WebSurface` for the picture
and touch, `WebInput` and `WebKeys` for typing, `WebBridge` for `addJavascriptInterface` (its object refuses a page's
`Object.freeze`, as a device's does: webview.md, "The object a page sees"), `WebServices` for the rest.
`WebShadows` has the rows that take Robolectric's stand-ins away. `WebEngine` is the slot's one engine process, shared by all
its views and spoken to in the DevTools protocol over a pipe (`apksim-browser webview`), so no port is open. It starts with the
first real load or `evaluateJavascript` and ends with the app; an app that only creates WebViews, or warms them up with
`about:blank`, starts none. Its sandbox is on, as the window's is and for the same reason, and `boxed` around it closes the home
folder, the state folder and other disks but for its own profile. The app keeps the two callbacks that decide things
(`shouldOverrideUrlLoading`, `shouldInterceptRequest`) and `file:` addresses, which it reads itself (`Fetch`): the engine cannot.

**No engine** (not installed, a Linux without `libwebview.so`, `--no-network`): the view shows a notice with the reason,
`onReceivedError` is called and nothing else (no `onPageFinished` for a page that never was), and stderr has the known-gap
line. When the page's process ends the app hears `onRenderProcessGone`, as on a device.

What had to be found out, each held by `scripts/webview-engine-check.sh`:

- **A load waits for what the page must find** (`WebPage.prepare`, `navigate`). The browser process navigates by itself, so
  a page could run its scripts before the bridge was in, or crash a renderer still starting. `navigate` sends a
  command that only the page's process answers, and goes after the answer. `stopLoading` in between drops the load.
- **A synchronous bridge call is a `prompt()`** the page waits in; the call itself comes by a binding, because the prompt's
  text is cut at 10,240 characters and a binding's is not (3 MB came whole each way). 0.65 ms a call. The prompt is known by a
  secret the page's own scripts cannot read.
- **Input is held while a dialog is open** (`WebPage.input`). Chromium drops keys and mouse events then and answers
  them as done, so a letter typed while the page was calling the app was lost (about 1 in 80). What crossed with
  the opening is sent again after it closes; touch and committed text take another way there and are only held.
- **A script that edits has its turn in the same queue** (`WebPage.inputEverywhere`), and what comes after it waits for every
  frame's answer. Scripts and input reach the page by two ways: text sent right after a script was there before it in 169 of 200
  tries, a key in 165, so a word that a keyboard took back and wrote again came out wrong.
- **What a keyboard deletes around the selection is not the selection** (`InputConnection.deleteSurroundingText`,
  `apksimDelete`). Backspace deletes the selection first, and the protocol has no command for the rest. The script moves the
  selection there, deletes as an edit (the page gets its `input` events, undo works) and puts the selection back. It uses
  `Selection.modify`, which works in an `email` or `number` field too, whose offsets a script may not have.
- **Nothing past the cache** for `LOAD_CACHE_ONLY` and `setBlockNetworkLoads(true)`, which Chromium's WebView treats alike
  (`WebPage.cacheOnly`): the engine is told that it is offline (`Network.emulateNetworkConditionsByRule`), and what is not kept
  is `ERR_CACHE_MISS`. `navigator.onLine` stays true.
- **An exception in the app's `shouldInterceptRequest` ends the app**, as on a device: it is thrown again on the main thread,
  with its own stack. It was swallowed with the request left waiting. One in the stream the app gave fails that request only.
- **`onPageFinished` alone for an aborted load** (a link the app took, a refused certificate, one that was overtaken): Android's
  `AwWebContentsObserver` does the same.
- **The app's changes reach a page that goes on by itself.** An interface added or removed, DOM storage and the cookie
  settings hold from the next document on, whoever asked for it (`WebBridge.changed`, `WebPage.cookieSettings`).
- **Whose document a request or a commit is, is known by its loader's id** (`WebPage.started`, `Navigation`), not by its
  address: the engine writes an address in its own way, and two loads may share one. It begins the app's loads one by one, with
  a `Page.frameStartedNavigating` each. It ignores a second load of the address it is just loading, so a second one that brings
  something else is sent after a `Page.stopLoading`.
- **"Committed" comes from the page's process, and the engine's own may not know it yet.** Asked at once, it told of
  the history entry before, or `Not attached to an active page`, and for a frame of its parent's storage key: the page
  was kept under another entry (going back showed an error), and the frame's site was not on the list of what to clear.
  `WebPage.historyWith` and `storageOf` ask again until the answer is about this document, for half a second at most.
- **A page of more than 2 MB is no address** (`WebPage.unnamed`): Chromium drops a longer `data:` URL. The page is given as the
  answer to a request for `http://apksim.invalid/N`, with a CSP `sandbox` that gives it the origin of a `data:` page, none.
- **Extra headers stay with the address** (`WebPage.extra`), for a reload, history and a link to it, until a load of it
  brings others or none; `Referer` goes with the one load. So does Chromium's `AwContents`.
- **Every frame is asked for what Copy and Cut take**, and the one with the focus answers (`apksimSelected`): the frames' scripts
  are apart, and only the main one was asked. A cross-site frame is in the page's process, so its script is in the same session.
- **The picture** is the protocol's screencast at the view's own pixels, acknowledged after the main thread took it; JPEG
  while large pictures come often, else PNG. Text at 822x1782: 60 fps either way; a page of noise: 35 fps as PNG, 60 as JPEG.
  Touch goes to the engine, which scrolls and flings; the view's scroll position is the one in the picture.

**Cookies and storage.** Between runs the app's cookie file is the truth (`ShadowSimCookieManager`), so *clear data*, a copied
slot and a slot from before there was an engine are right; `WebCookies` fills the engine's store at its start, and while it runs
`CookieManager` asks the engine. A partitioned cookie is kept under the site of the page around it: `getCookie` gives the ones of the
address's own site only and `setCookie` with `Partitioned` stores there, as Chromium's `android_webview/browser/cookie_manager.cc`
does (the engine lists those of every site, and they were all given). `localStorage` and IndexedDB are in the profile, `STATE/browser/PACKAGE/SLOT/ID/webview`.
A marker in the app's own data (`app_webview/apksim`) says whether they still belong to it: with the marker gone, what
`SLOT.device/webview-storage` lists is cleared before the first page. That file has storage keys and not origins, because Chromium
keeps a frame's storage apart in every site it is embedded in and clears it only by that key (`Storage.getStorageKeyForFrame`,
`clearDataForStorageKey`); `clearDataForOrigin` leaves it and still answers with success. The engine clears only through a page: what `WebStorage`
deletes with no WebView there stays in the file with a `-` in front until the engine has said that it is gone. A document that is
shown when its site is cleared may store more afterwards: its key stays on the list, so `getOrigins` still has the site then.
`clearCache` goes the same way (`-cache`; `Network.clearBrowserCache`, which drops what is in memory too), because the cache is
all views' and the view it is called on may have no page. A page that a script closed takes no commands though its view lives on:
one that is told to clear something then answers `Session with given id not found`, so `WebPage.closed` takes it off the list.
Session cookies outlive a restart, as with Chromium's WebView on a device (webview.md "Cookies"): `removeSessionCookies` ends them.

**What it costs**, with a small local page, the medians of one run (M-series, 30 cores, 96 GB, busy with other work; memory
is `footprint` per process, added up, 6 s after the page):

| | 1 instance | 10 at once |
|---|---|---|
| No page yet: engine processes; the app itself | 0; 81 MB | 0; 81 MB each |
| First WebView page, engine start included | 0.33 s | 0.63 s |
| A page after it | 0.06 s | 0.06 s |
| WebView engine; the app itself | 74 MB; 102 MB | 75 MB each, 745 MB in all; 96 MB each |
| Browser window's engine (headless), when one is open | 226 MB; page asked for after 0.6 s | 228 MB each (221 to 435), 2.8 GB in all; 2.0 s |

`footprint` ends with a "Summary Footprint" line when it is given several processes: adding that too doubles the result.

An app without a WebView pays nothing that could be measured: the test app's cold launch is 7.60 thousand million instructions
before the WebViews and 7.63 after (`/usr/bin/time -l`, medians of 8), the peak memory 114 MB both times.

**A real app:** Wikipedia for Android (`org.wikipedia` in `scripts/corpus.json`), whose articles are a WebView with a bridge:
an article opened from its link, scrolled, a link in it tapped (the app's own preview came up), the next article read, and
*Find in article* gave 1/22 with the match marked.

**The User-Agent is an Android WebView's** (`webview/WebViewAgent.java`, which the Mac's WebKit engine uses too): `Mozilla/5.0 (Linux; Android
VERSION; MODEL Build/ID; wv) ... Version/4.0 Chrome/N Mobile Safari/537.36`, with this device's version, model and build, and N the version of the
WebView package the app is told of (`Mac.CHROMIUM`), not of the engine. `getDefaultUserAgent`, a new page's settings, the
header and `navigator.userAgent` say the same, and the client hints (`sec-ch-ua`, `navigator.userAgentData`) agree with it. Before, all of it said
`Macintosh` and `HeadlessChrome`. An app's own string is sent as it is, and without hints unless it keeps the default in it, as Chromium has it.
A site that turns WebViews away will do so here too: Google's sign-in refuses embedded pages by policy. `navigator.webdriver` is the engine's own.
`navigator.hardwareConcurrency` is the device's number of processors, as `Runtime.availableProcessors` has it (a test run's and the browser window's stay the Mac's): the protocol's
`Emulation.setHardwareConcurrencyOverride`, sent to every page before its first script and to every worker before it runs. A page's session covers its frames, but not
its workers: `WebEngine.device` attaches to a page's workers, to theirs, and to the profile's shared and service workers (`Target.setAutoAttach`, each held until it
has the number). A service worker that starts again after its process died keeps its session, is held again and sends `Inspector.targetReloadedAfterCrash`, not
`Target.attachedToTarget`: `WebEngine` lets it go at that, or every page of its site would hang. **Not done:** the engine does not stop an idle service worker while
somebody is attached to it, so its globals last as long as the engine, where a device (and the engine alone, after about 34 s) stops it.
`navigator.platform` is "Linux aarch64", and `navigator.deviceMemory` the device's memory as Chromium rounds it for Android: the nearest power of two in GB, 1 to 8
(`approximated_device_memory.cc`; `PageScripts.memoryGb`), and only for a page with a secure origin. Before, they were "MacIntel" and the Mac's 32. The protocol can set neither for a worker, so a script does
(`PageScripts.device`), at the same moment as the number above: in every document before the page's own scripts, and in every worker while it is held. **Not done:** a site that asks for the memory as a
header (`Accept-CH: Sec-CH-Device-Memory`, `Device-Memory`) gets the Mac's: the engine writes it, and `Fetch.continueRequest` changes one header only by giving the whole list, `Referer` in it, which the
engine then keeps through every redirect. Putting the number right that way told a second site the page's whole address, where the policy lets it have the origin (`redirected` checks GET, POST and preflight over two such hops). Measured on an emulator of API 36 with WebView 133: the same platform in page, frame and worker, with an app's own User-Agent too; 2 for 2.5 GB, 8 for 7.6 GiB, undefined
over http. In a test run the memory and its header stay the Mac's, as the number of processors does, while the platform is the device's. Everything about the browser window (above) is the engine's own too: it is not a WebView. `webview-engine-check.py` (`cookie_rules`).

**An app's own provider.** A device's `WebViewFactory.getProvider` answers the static field `sProviderInstance` before
anything else, so an app that writes a provider of its own there (reflection, at startup) makes every later WebView, and
its own provider hands each view's `WebViewProvider` on inside one of the app's. A large app does this to stand in front of
every view's `WebViewClient`: its client writes a token into each page it answers, and its bridge refuses, without an error,
a call that comes from a page with no token. The shadows made the views themselves and never read the field, so the app
took its hook for installed while no view went through it: such a page loaded and drew, and nothing it asked the app for
was answered (a row that opens another page did nothing, a list the app fetches for the page stayed empty). Both factory
shadows (`WebShadows`, `WebViewShadows`) now answer the field first and, as a device does, write the provider they make
there (`AppsWebViewProvider.orElse`), for an app that reads the field rather than `getProvider`'s answer. The two places
that took a view's provider for apksim's own reach it through the app's, by its view delegate (`WebViewImpl.pageOf`, for a
window a page opens, and `SimWebView.of`, for androidx.webkit). Checked, each failing without its part of the change:
`webview-engine-check.py` (`strict`: the fixture's `hook` command said `hook 0 0` before and `hook 1 1` after, and the
window a page opens behind the app's provider never loaded) and
`WebViewInterceptTest.theProviderAnAppPutInTheFactoryMakesItsWebViews` on WebKit (0 views made by the app's provider
before; `WebViewCompat.getProfile` threw `ClassCastException`). The framework's order was read from the `android-all`
jar's bytecode; the test was not run on an emulator (none was running). Not done: the field is not reset between the tests
of one `--instrument` run, as a device's one process keeps it, so an app that puts its provider there in every
`Application.onCreate` without remembering wraps its last one again in each test. An app that wraps the view delegate too
is not reached by the two places above. The ART engine has no `android.webkit.WebViewFactory`, so such an app's hook
fails there with `ClassNotFoundException`, which the app this was found in takes for "no hook" and lets its bridge answer.
The owner's app itself was not run with this (read in its code, not measured in a signed-in session).

Limits, all without a silent success where there is something to answer:

- No WebGL, web content in the accessibility tree (`ui tree`, `nodes`, screen readers), fullscreen video, zoom,
  `textZoom`, `pauseTimers`, `PictureListener` or favicons. No date or colour picker. No message channels
  (`createWebMessageChannel`; `postWebMessage` without ports works).
- A page gets no camera, microphone or location. Service workers' requests do not come to `shouldInterceptRequest`,
  nor do `content:` pages load. `MIXED_CONTENT_ALWAYS_ALLOW` is not followed.
- Bridge calls from a frame of another origin or a sandboxed one are not answered.
- A bridge call in `beforeunload` is made, but returns `undefined` (a page that is leaving gets no `prompt`). One in `pagehide`,
  `unload` or a `visibilitychange` on leaving is never made: the engine does not deliver the binding's call then (measured).
- Reload, back and forward to a `postUrl` page ask for it with GET, and `onFormResubmission` is not called.
- The app lives on whatever `onRenderProcessGone` returns; a device ends it for `false`.
- `WebViewDatabase` keeps no HTTP passwords, and `useHttpAuthUsernamePassword()` says so with `false`.
- With `LOAD_CACHE_ONLY` a kept answer that has expired counts as a miss, and with `LOAD_CACHE_ELSE_NETWORK` the site is asked
  about it; Android shows it either way.
- Kept but without effect: `setMediaPlaybackRequiresUserGesture`, `setMinimumFontSize`, `setAllowFileAccessFromFileURLs`,
  `setAllowUniversalAccessFromFileURLs`.
- With `setAcceptCookie(false)` pages get none of the app's cookies and `document.cookie` is empty; a response's stay in the
  engine until the app accepts cookies again, which drops them.
- `saveState` keeps addresses and `restoreState` loads only the current one. In `onReceivedSslError` the certificate itself is
  empty; its error and address are right.
- The network tap, `--network record` and `replay`, and the flight recorder do not see a page's traffic.

## Proxy

`APKSIM_BROWSER_PROXY=http://HOST:PORT` (or `https`, `socks5`) for one launch becomes `-Dapksim.browser.proxy`: one endpoint for
the instance's browser and its WebViews, not kept for the next launch (a standby starts without it). It covers those only, not the
app's own connections (there is no `--proxy` yet; that option can set the
same property). On an ordinary APK launch the helper refuses an invalid endpoint rather than opening the page
without the proxy. For a saved instance, the CLI and manager refuse it before launch. No user name or
password in it: an argument is visible to every process.

`apksim instance start` drops the shell's other `APKSIM_` options and once dropped this one too: the instance opened with its
browser and WebViews on the Mac's own connection, and nothing said so. Now `browser_proxy` in `scripts/instance.py` hands
it to that launch, says that the app's own connections are not covered, and refuses what it cannot apply: a value that is no
proxy, and an Android emulator instance, whose browser is Android's. `PROXY_ADDRESS` splits the URL;
`proxy_host` accepts a host name, dotted decimal IPv4 with all four numbers, or IPv6 (bracketed in the URL).
Brackets alone do not make an IPv6 address. A short IPv4 address could instead be expanded by Chromium and no
longer match the resolver rule. Creation checks a separate proxy host with the same function, without resolving
it. Reading a saved manifest still accepts the old spellings: its proxy stays visible and blocks start. Neither the messages, `instance.json` nor the log have the value. A cold launch that starts
itself over is an `exec` of the same command line, and one that came from a standby has the launcher's client run it
again with the same environment, so both keep it. The manager passes its own environment on (`Launcher.environment`); it reads no stderr of a `start` that went well, so
the answer of `--json` has `browserProxy`, for its notice.

The flags (`proxyFlags`) and what each stops:

- `--proxy-server`, with `--proxy-bypass-list=<-loopback>`: Chromium otherwise goes to localhost directly.
- `--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE proxy`: no DNS from this Mac; the proxy resolves names. With `socks5`
  too, since Chromium sends it the name. The rule compares `proxy` with the host as Chromium keeps it: an IPv6 address
  without brackets and in its shortest form (`bareHost`). As it was typed, `[::1]` was not excluded and every page failed.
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
  result, a download, a sign-in that ends after `home`, a site the app takes part of, the proxy (at IPv6 addresses too, short and long), a dead one, a wrong value, the
  launch after it from a standby, a saved instance started with the variable (through the proxy, a dead one, a wrong value, and the next start
  without it), and no code in any log. `--no-network`, headless and with a window: no link opens anything; and
  the engine's program started inside that sandbox with its own off, on a page that tries loopback, the Mac's address, its
  `.local` name and STUN: nothing arrives, though all of it does outside. Its site and provider are local.
- `scripts/check-no-network.sh` (CI): the helper refuses under `--no-network` and in a beamed instance.
- `scripts/webview-engine-check.sh` (needs `apksim browser install webview` and the Android SDK; about a minute; not in CI): `testapks/webview-fixture`
  against a local site, all of "WebView" above: loads, callbacks and their order, the bridge, dialogs, errors, history, touch, typing,
  deleting around a selection, the cache alone, an app that throws, the picture, two instances' cookies and storage, a restart, cleared data, the proxy alive and dead (at an IPv6 address too; addresses, a posted body, a load's own headers, a downloaded file; WebKit asked for by name is not taken; after `adb install` of another build started the instance over, cold and warm, a saved instance too), a killed page process, no engine.
  `--no-network`, from a cold start and from a standby: no engine process, no request, and an error that names the option, a
  reload's too. The app cannot go around that: the helper started inside its sandbox refuses, and the engine's program started
  there with its own sandbox off runs its page, but nothing it tries arrives (loopback, the Mac's address, its `.local` name, STUN
  over UDP), though all of it does outside.
- `scripts/check-sandbox-writes.sh` (CI): `STATE/browser` closed to the app.
- By hand: `--window background`, two instances side by side.

Not done: Auth Tab's own result contract (androidx.browser 1.9), Custom Tab colours, menus and
`CustomTabsCallback`s, saving downloads and file uploads in the page, the flight recorder replaying what the browser gave back.
