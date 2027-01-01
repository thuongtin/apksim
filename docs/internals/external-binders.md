# External Bound Services (`dev.apksim.ExternalBinders`)

`ExternalBinders` is a small, zero-overhead seam for registering external bound services and
synthetic package/service visibility on `PackageManager`:

- **Lazy binding (`ExternalBinders.register`):** records a `ComponentName`, an `Intent` matcher,
  and a `Function<Intent, IBinder>` factory. The factory is invoked only when `Context.bindService`
  matches — never at registration or during `PackageManager.resolveService` / `queryIntentServices`.
  Returning `null` from the factory causes `bindService` to return `false` cleanly without invoking
  `onServiceConnected(null, null)`.
- **Synthetic package merging (`ExternalBinders.registerPackage`):** installs or merges synthetic
  `PackageInfo` (preserving signing certificates in both `signatures` and `signingInfo` and the
  higher `longVersionCode`) plus activities and services on `ShadowPackageManager`, so independent
  subsystems targeting the same external package (for example `com.google.android.gms` or
  `com.android.vending`) do not clobber each other.
- **Fast path & lazy allocation:** `ExternalBinders.hasEntries()` is a single volatile boolean
  (`false` on ordinary launches and standby JVMs), and all internal registry collections remain
  `null` until the first registration, so `TestActivities` and `ShadowSimPackageManager` allocate
  nothing and do no extra work unless an external binder is registered.
- **Per-binding delivery:** `activeBindings` reuses a connection's token across concurrent
  multi-service binds (binding A then B on one `ServiceConnection` without unbinding delivers both),
  while `unbindService` removes the token so a later rebind gets a fresh token and stale queued
  callbacks never fire.
- **Reset & instrumentation teardown:** `SimRunner.SimTestEnvironment.resetState()` calls
  `ExternalBinders.clear()` (only if `ExternalBinders` was loaded), clearing registrations,
  synthetic package tracking, and active bindings between tests in the same JVM.
- **Services that outlast a test (`ExternalBinders.registerLasting`):** the reset also discards an `onServiceConnected` still
  queued on the main looper. A client the app keeps in a static (Play services' library does) then waited for it in every later
  test of the run, when the first one ended while it connected. Such a bind is made again when the service is registered for the next
  test, and so is one made between the two. Both Play services pilots and Health Services use it (`EndsAtOnceTest`,
  `ExternalBindersIsolationTest`).

## Opt-in Fused Location pilot (`--experimental-gms-location`, #1011)

Built from `experimental/gms-location/` into `work/experimental/gms-location.jar` by
`scripts/build.sh` (kept outside `work/apksim.jar` and not staged in Docker/release packages).
Added to `-cp` only when `--experimental-gms-location` is passed (cold launches only) and
installed reflectively from `ShadowSimInstrumentation.callApplicationOnCreate` before
`InstallState.beforeApplicationOnCreate` so startup providers and `Application.onCreate` see GMS
in both live launches and `--instrument` runs.

- **Scope & limits:** implements `FusedLocationProviderClient.getLastLocation()`, `getCurrentLocation()` and
  `requestLocationUpdates()` with a `LocationCallback` or a `LocationListener`, backed by `LocationSim`. A request gets the
  fix there is at once and then each one `LocationSim` sends, a second apart or as `location` sets it (`setMaxUpdates` counts
  them), whatever interval, smallest distance or batching it asked for. `setDurationMillis` ends a request: at the first fix
  after it, on the device clock. The client's `getCurrentLocation()` (without the newer service features it falls back to
  an update request whose listener id starts `GetCurrentLocation@`, without `setMaxUpdates`, and forgets its listener
  without telling the service) is answered once and not kept: with the fix there is, or else at once with null
  (`ILocationCallback` transaction 3), without waiting out its duration as a device may. No updates to a `PendingIntent` (the task
  fails and a log line says so), `LocationAvailability`, settings check or geofences. With only `ACCESS_COARSE_LOCATION`,
  coordinates are coarsened to a ~2000 m grid (accuracy `>= 2000 m`, latitude clamped to
  `[-90, 90]`, longitude wrapped to `[-180, 180]`, fine-only fields stripped).
- **Verification:** `scripts/fused-location-pilot-check.sh` is a manual source-checkout check
  (not wired into `ci-smoke.sh`, since the Docker image does not stage `work/experimental/`). It
  verifies out-of-JAR packaging, disabled zero-classload baseline, fine/coarse-only/date-line/
  revoked/cleared/fresh-launch cases, location updates, `getCurrentLocation()` with and without a fix (and, by a class
  histogram, that none is kept), `setDurationMillis`, and an `--instrument` journey (`FusedLocationInstrumentTest`).

## Google sign-in (`--google-sign-in FILE`)

User documentation, the research behind it and which apps it can serve: [google-sign-in.md](../google-sign-in.md).
Built from `experimental/google-sign-in/` into `work/experimental/google-sign-in.jar`, cold launches only, installed by
`GoogleSignInPilot.install` before `Application.onCreate`, like the location pilot. A launch without the option loads
none of it; the runtime holds the seam only (`SignInProvider`).

- **Classes:** `GoogleSignInPilot` (the ways in: Credential Manager, the two sign-in screens, the control command),
  `GmsSignInBinders` (the two bound services and the package stand-ins), `SignInFlow` (one turn at a time: chooser,
  browser, token, answer), `GoogleOAuth` (the code flow and every check of an ID token), `LoopbackRedirect`,
  `GoogleAccounts` (the slot's file), `GoogleSignInConfig`, `SafeParcels` (the library's parcel format).
- **Ways in:** `CredentialService` offers each Credential Manager request to `SignInProvider.current` first and answers
  as a phone without a provider when it declines. `ActivityResults.outside` does the same for an intent that leaves the
  app, before the browser. The older API's own `SignInHubActivity` starts `GOOGLE_SIGN_IN` in Play services;
  Identity's service gives a `PendingIntent` whose number stands for the request.
- **`ExternalBinders.refuseOthers(package)`:** a bind to any other service of that package answers `false`, so an API
  without a stand-in fails with its usual status instead of waiting. Services registered by another pilot stay.
- **The packages look installed only to the app's own library** (version and Google's public certificate, as in the
  other pilots): it stops before the first bind otherwise. Nothing of this reaches Google.
- **The version is a promise.** With a current one, the Maps library (which asks for 13.4) loads its code from the
  package and throws `IllegalStateException` out of `onCreate`. So an app with a Maps key is told 12.8.74: older than
  Maps wants, newer than GoogleSignInClient wants (12.4.51). One Tap wants 17.8.95 and reports an update too.
- **A wrong audience is never handed out.** `SignInFlow.unserved` compares the app's server client ID with the file's
  `client_id` and `serves` before anything is shown.
- **The sandbox:** the launcher's profile denies `file-read-data` on every `apksim-google-accounts.json`, and with the
  option allows this launch's slot names again. The allow must name the same operation: measured, an `(allow file-read*
  ...)` after a `(deny file-read-data ...)` leaves the file closed. Reading is not the only road: without the write
  rules, a launch renamed the file (or its folder, or swapped it with `renamex_np`) and read it under the new name. So
  the file is matched by name in any folder (a name no app would use), its writes are denied, and no `NAME.device`
  folder may be unlinked. Nor may any folder above it, up to the root (`path-ancestors`): measured, an app moved the
  package's folder out, renamed the device folder there to a slot it may read, and moved it back. `file-clone` is denied
  on the same folders, because `clonefile` copies a whole folder and the sandbox asks about none of the files in it; a
  clone of the state folder also held the browsers' cookies. Folders inside a device folder still clone (the flight
  recorder). The profile was tried on macOS 27.2, and CI's `startup-gate` runs the check on macOS 15; nothing older was
  tried, and a system without the `file-clone` operation would refuse the whole profile. Deleting and renaming are one
  operation (`file-write-unlink`), so `--fresh` without the option leaves `apksim-google-accounts.cleared` beside the
  file (`Storage.clearDataDir`), and `GoogleAccounts.sweep` deletes the accounts when a launch with the option first
  asks for them. An app can leave that mark too, or delete it: accounts are forgotten or kept, never read or planted.
  Letting `--fresh` empty the file was tried and is worse: an `(allow file-write-data ...)` by name outlives every later
  `(deny file-write* ...)`, so each app, a beamed one too, could write any file of that name on the Mac.
  `scripts/check-sandbox-writes.sh` tries each road.
- **Copies of the device folder** leave the accounts out: `SlotPack.add`, `FlightRecorder.cloneDevice` and
  `KeptSlot.restore` (`scripts/crawl.py`).
- **Without asking:** `SignInFlow.begin` takes the one account by itself only while it is the one signed in
  (`GoogleAccounts.signedIn`), so sign-out and `clearCredentialState` end auto-select. An account the app names
  (`setAccountName`) is taken too, signed in or not. A `knownOnly` request offers no new account, and `back` refuses one
  that arrives through a known account's visit to the browser.
- **Check:** `scripts/google-sign-in-check.py` (by hand; scripts-docs-ci.md). Not done: rotation while a sign-in is
  open (the recreated activity gets no result), scopes beyond the profile, server auth codes, phone number hints, warm
  launches, an account at Google itself.

## Local service plugins

The [two client traces](external-service-trace-note.md) share package discovery and lazy service binding.
`ServicePlugins` exposes those through `dev.apksim.plugin.PluginContext`. The two existing pilot flags
still use their own implementations. Plugins use ordinary `ExternalBinders.register`, with no reconnection
of unfinished binds across tests, unless they say `lasting=true` (below).

`Main` checks the selected JARs' descriptors before app code. `TestActivities` installs them at the same
point as the pilots, skipping the runner probe. Each JAR gets its own loader with the platform loader as
parent. API types and Android's (`android`, `dalvik`, EGL's and GL's interfaces, and by name those the
runtime has of `org.json` and `org.xmlpull`) come from the runtime, but not `android.support`, `android.arch` and
`android.databinding`: they are libraries', and without that rule a plugin that bundles
some of them got the app's copy instead. `SimRunner.resetState` clears bindings, then closes
plugins and their loaders in reverse order, but for the loader of a `lasting=true` plugin. `Standby.onHalt` covers the process exit paths that skip JVM
shutdown hooks. Trusted plugins must stop their own work and avoid putting state in shared classes.

**`lasting=true` in the descriptor** is for a service whose client the app keeps in a static, as Play services' library does: the app's
classes stay from one test of a run to the next, and so does the Binder in that client. With a loader per test, the client called into a
closed one, and a class that nothing had needed before was not found (`NoClassDefFoundError`). Such a plugin has one loader until the process
ends, and `registerLasting` for its services, so a bind the reset cut off is made again. A service it registers for one test and not for the
next is refused there (`ExternalBinders.notLasting`). A portable declaration still reserves its component
for duplicate checks when private or disabled. Only a successful registration keeps the service eligible
for reconnection. `LastingEligibility` alternates both kinds of refusal with successful binds across tests.
- Reset between tests as for any plugin: the instance, its registrations and packages, and `close`. Only its statics stay, and `close` has
  to reset them. A Binder the app kept belongs to the earlier instance, so state both need goes in a static.
- It is a choice of the plugin's, and not the rule for all, so that the others start every test with fresh statics whatever `close` does.

**Other apps' activities (`PluginContext.addActivity`).** A sign-in or payment screen is an activity of another app, so its start was
cancelled in a running app, and only recorded in a test run. `ServicePlugins.startActivity` takes such a start where Robolectric's
Instrumentation gets it (`TestActivities`), because only there is it known which activity or fragment asked. The plugin's handler runs on the
main thread after the call. Its answer goes to `onActivityResult`, or to the ActivityResult API over it.
- A start that names or resolves to an activity of the app is never offered, nor one that another app takes, on the shared desktop (while its apps launch too) or run by
  the system (`Host.appStarts`: the app's own PackageManager may not see that app). A test run still records the start, and a blocking
  `ActivityMonitor` of the test, or Espresso's `intending`, comes first.
- `startIntentSenderForResult` is answered too. Robolectric's `PendingIntent` does not say which activity sends it, so
  `ServicePlugins.SENDING` does. A `PendingIntent.send()` has nobody to answer.
- Both intents go through a `Parcel`, as between two processes, so each side reads a library's `Parcelable` as its own copy of the class.
- The handler and the answer wait until no activity is inside a lifecycle transition (`ActivityController.whenSettled`).
- A start with `FLAG_ACTIVITY_FORWARD_RESULT` answers the activity that started the one handing on, in another app on the shared desktop too.
  `Host` takes that request over (`ServicePlugins.forward`) before it ends the activity in between, whose finish would answer it as cancelled. A test run has no such requests.
  A request that came from another app of the system (`system deliver`) is handed on the same way, by its token.
- A start for a result with `FLAG_ACTIVITY_NEW_TASK` gets its cancelled answer at once, as Android gives it, and the plugin's leads nowhere. A forwarded one too.
  Not so without a plugin: `Host.updateActivityStack` keeps such a request for the app's own activities, except on the shared desktop.
- Permission requests, activity starts too, stay with `--permissions` and the dialog.
- The answer finds the activity after a `recreate` or `process-death` too.
- An answer after the plugins are closed is dropped, so a test hears nothing of the one before.
- Not done: the app's activity stays resumed behind the stand-in, where a device would pause or stop it, and an answer
  while the app is in the background comes at once, not on its return. A platform fragment's `startIntentSenderForResult` is not offered, and the app's other processes (`--processes declared`) have no plugins.

**Control commands (`PluginContext.addCommand`).** What a developer does with a simulated service (deliver this push message, decline the next
payment) is a control command, `plugin ID [ARGS...]`. Under the plugin's id, as a name of its own could be one that apksim gets later, and in a
test run would have hidden apksim's own that only a running app answers. `Host.runCommand` answers it, and `AdbShell.testRunControl` in a test
run, both on the main thread, and it goes with its plugin before the next test. As apksim cannot know what a plugin's command does, it runs
after the input sent before it (`Host.afterInput`), as `open` does, and counts as a write under `claim`. An exception, or a class missing from
the JAR, is a failed answer and not a crash of the app. The log has its class and frames but not its text, which may quote an argument. After
`am force-stop` the app stays stopped until a command starts an activity (`scripts/service-plugin/stopped.py`), one started later than the
command's answer aside. Not done: the flight recorder does not keep these commands, so a replay does not repeat them.

**System services (`PluginContext.addSystemService`).** Some of a vendor's services are reached through one of the platform's: Google's sign-in is a
provider behind Credential Manager. A plugin's binder of that name is what `ServiceManager` gives, so the framework's own manager, parcels and
callbacks stay in between. Robolectric's binder of the name is taken out until the plugins are closed, and put back for the next test
(`ServicePlugins`), so that a lookup costs nothing more without plugins. `EmptyServices` has a credential service of its own, and leaves it to the plugin's.
A manager got before `onInstall` (`attachBaseContext`) keeps the service it had. `NotificationManager` and `AudioManager`
keep theirs in a static, so a plugin's for `notification` or `audio` stays the first test's binder: such a plugin needs `lasting=true`, and one binder for all
tests. The translation and app widget managers always have apksim's stand-in: a plugin's service of those names is never asked by them. Not done: a manager that a shadow
answers for (most of Robolectric's) does not ask its service, `healthconnect` and `webviewupdate`, which apksim publishes at times of its own, are refused.
On ART, `ServiceManager.getService` gives an app or a library the plugin's binder, as it does here, and the binder answers in `onTransact`, as for a bound service. The interpreter's own managers have no
service behind them and don't ask it: Credential Manager there says that there are no credentials, plugin or not.

`scripts/build.sh` writes the API classes to `work/plugin-api.jar` for plugin authors. See the
[example](../../examples/service-plugin/) for the format, build and `scripts/service-plugin-check.sh`.

### Service plugins in the standalone DEX interpreter

An explicit `--plugin` opens the sibling `work/art-plugin.jar` in a loader private to the run.
`dev.apksim.art.ServicePlugins` has no dependency on host Android types. The adapter in `art/plugin/`
supplies the API 1 interfaces and a small Android API for Java plugins. Each selected JAR has its own
loader with the JDK platform as parent. The adapter shares Android and plugin API types and the public Android JSON classes by name.
The build compiles the kit's JSON sources into the adapter only. Libraries in `android.support`,
`android.arch`, `android.databinding` and extra classes such as `org.json.XML` stay private. This isolates
dependencies. Plugin code is trusted host Java and can use host files and networking even if the
guest runs with `--no-network`.

On ART, `PluginContext.addControlCommand` registers a fallback verb and
`addActivityResultHandler` registers an ordered handler for unresolved external activities.
Both registrations close after install and are cleared at reset. The adapter converts Intent fields
and extras through the service bridge. The main queue delivers a reply to the original caller.
`ArtExtensions` and `ServicePluginTest` check the JSON loader, command precedence and results over four guests.

`Framework.application` installs the plugins after attach and before providers. `Packages` and
`Services` consult the same registry that a Java plugin sees. Discovery calls the matcher, binding
calls the handler, and unbind invalidates the connection token before a queued callback can run.
`Binders` forwards transactions through the guest's real `Parcels` storage. Instrumentation gets
fresh registrations and instances per test. A lasting plugin keeps its class loader and can
reconnect a Java client whose previous callback was still pending. Each test starts a new guest VM.

`scripts/art_plugin_check.py` and `ServicePluginTest` exercise the greeting, the independent Java
probe and guest package discovery, unbind/rebind and Binder requests. The lasting-service/client
pair runs five instrumented tests with four reconnects. A first install that deliberately
fails in the four-method install suite must leave no service visible in the remaining three tests. `PortableProbe` shares one endpoint across two
clients and returns another for a third client. It checks typed extras and Parcel arrays, final
unbind, rebind and one destruction per endpoint at teardown. The portable fixture also sends
a nested Bundle with bytes and a boolean on an explicit bind, writes a long into a separate
Parcel and reads both back from the test-only `PortableExtras` service. The plugin adapter uses
the same field layout as `Parcels` for Message and Intent in both directions. `ServicePluginTest`
checks their fields and the following word. It also checks strong binder alignment and that a plugin
handling a typed file descriptor leaves no extra duplicate after the Parcel is truncated and the
reader closes its copy. The offline Messaging pilot also exercises a reply
to the guest's Messenger through this path.

`PortableRuntimeRegistry` and `PortableArtRegistry` translate the same `PortablePlugin` API.
A portable plugin receives one registry for the duration of installation. ART closes
registration even on failure. A disabled or private service reserves its component name
without becoming available to clients. `scripts/art_plugin_check.py` checks both paths.
`EndpointBindings` counts by endpoint identity per installation. Connections keep individual
release callbacks, including when one ServiceConnection has several binds. The DEX side passes
data through `ServicePlugins.GuestParcel` and maps callbacks back to guest binders. Synthetic
packages expose service metadata, legacy signatures and SigningInfo. Separate plugins can add
services to the same package. Generic Android framework classes and arbitrary Parcelable
implementations remain outside the Java adapter.

`scripts/build-portable-pilots.sh` builds separate opt-in descriptors against the standalone API.
The ART launcher resolves the two experimental GMS switches relative to art.jar. The shell checks
for the older Android-specific JARs only after dispatching ART. `scripts/portable-pilot-check.py`
runs the offline clients on both engines. The Wearable pilot handles local messages and an empty
peer list. The Measure pilot reports heart rate capability on watches only. No paired transport,
cloud registration, exercise session or live measurement is supplied by those plugins.

### A renderer for tiles and widgets
`PluginContext.addTileRenderer(TileRenderer)` lets a plugin draw the app's tiles and Wear widgets in place of the tile host (wear-tiles.md): a
tool with a renderer of its own, or a newer version of AndroidX's. Renderers are asked in the order they were added each time a tile or
widget is put on the screen. The first that returns a `Tile` has it. Null leaves it to the next one, and in the end to the tile host, which is not
needed when a renderer takes every tile. `TileRenderers` holds them; without a plugin nothing loads it but the `tile` command.
- The renderer gets the screen's context, the service, the tile's id, whether it is a widget and the container asked for. It returns a view, and does
  what the system UI does on a watch: binds the service, asks for the content, draws it and asks again when that is out of date. The hook is there, and
  not at "draw this layout", because renderers such as AndroidX's `TileUiClient` do the asking themselves.
- apksim keeps which tile is shown, the `tile` command, input, screenshots, whether the service has heard that it was added (`bind`'s `added`), and
  the requests for an update, which it passes on. `WearTiles` talks to the tile host through the same interface.
- `tile remove COMPONENT` of a tile that is not on the screen opens a `Tile` for it and calls only `remove`, without `bind`: the service still hears of it.
- `widgetUpdates` is the service a widget's app binds to send new content. The app keeps it when the widget is off the screen, so it outlives the `Tile`.
  Without one the bind is refused, and Glance Wear (alpha25) throws in the app.
- What a renderer throws when apksim calls it is in `tile`'s answer and in the tile's place on the screen, and the app goes on. After
  `close` or `remove` it isn't called again, and what it throws there is only in the log. What it throws in a
  callback of its own ends the app, as anything on the main thread does.

`scripts/renderer-plugin-check.sh` runs a small one, `scripts/renderer-plugin/Renderers.java`.
Not done: a renderer in the app's other processes. A plugin's code shares the JDK's, Android's and the API's classes only, so it brings its own AndroidX.
On ART, `WearRenderers` keeps the active tile or face in the plugin adapter. The renderer can bind its
own app's explicit service, with the guest's original Parcel storage. A widget update endpoint survives
closing the view until another one replaces it. Tile ids and registrations are scoped to the guest.
The adapter measures and lays out the view tree, clips drawing and dispatches taps front to back. It reports failures in the
status and on screen. The optional `WatchFaceRenderer` reads bounded entries under `res/` during open.
Only the launched APK and files explicitly supplied with `--watchface-apk` are selectable by direct control.
A bound WallpaperService can supply the surface when the registered renderers decline. WallpaperView
keeps the posted frame between draws and delivers surface, visibility and touch events. The separate
format runtime fixture uses PathClassLoader to instantiate a WatchFaceRuntimeService. The adapter
checks the DEX superclass chain and delays construction until the resource package is known. PluginWallpaper
then runs the service and its AndroidX CanvasRenderer2 in a new network-disabled Vm, with the selected
face's resources. Closing the surface releases shared assets, threads and databases. Only a read-only
runtime APK on the launch list is accepted. AndroidX control Binder transactions, asynchronous creation
and complication layers are outside this path.
