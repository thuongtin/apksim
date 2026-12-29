# Bring in upstream through fb82a13fc without a second maps list, and keep named WebView profiles off the fork's engine

- PR: #164, on thuongtin/apksim
- Why: upstream's 36 commits serve `/proc/self/maps` and `smaps` on a Mac, which the fork already did its own way, add
  WebView profiles to upstream's WebKit engine only, give `NativeActivity` its window, run
  `androidx.javascriptengine` on JavaScriptCore, sandbox the ART engine on a Mac and serve a second helper protocol
  over adb.
- Behavior to keep:
  - One maps mechanism: upstream's walker, served only with `--proc-maps` (`proc-self-maps.md`). The fork's own walker
    and the loader's naming of regions are gone. Its rules are in upstream's writer: a host file outside the app is named
    by its last part only, a line has the Linux kernel's space after the inode, and without the option `smaps` is the
    fork's one entry.
  - A library the loader mapped is listed by its full path, as upstream writes it, so that code which opens a path it
    read there finds the file. `dladdr` and `dl_iterate_phdr` give the short name.
  - With `--proc-maps`, `smaps` is upstream's full list, but its sizes are counted by the process's own page table, so
    that they add up to `statm`'s (`proc-self-maps.md`; upstream's summed to several times that). `ProcFilesTest`'s
    one-entry test is skipped there.
  - `ProcFilesTest` asks for a list longer than the 32 KB buffer, not twice that: with the startup cache (`work/app.aot`,
    after `train.sh`) a process has fewer regions and upstream's 64 KB was not reached.
  - A window whose Surface is gone has no size (upstream's rule, as on a device). The fork's thread fixture takes a new
    `ANativeWindow` for each test.
  - Named WebView profiles (`MULTI_PROFILE`) are offered only where pages are upstream's WebKit (`WebViews.webKit()`).
    The fork's own engine has one store, so a second profile would share its cookies.
  - `factory()` stays as the fork has it; upstream's `locations`, `geolocation` and `reset` are in, its `standIn()` is
    not.
  - `JsSandbox` hands the engine a whole-hour `GMT+05:00` zone as `Etc/GMT-5`: the JavaScriptCore of macOS 27 does not
    take the `GMT` form and falls back to the Mac's zone (UTC only for one without minutes, `GMT+05`).
  - ART stays opt-in (`upstream-9ea1631bc.md`). Its warning says it runs in its own sandbox on a Mac. Upstream's ART now
    takes `--no-sandbox`, so the fork no longer expects it to be refused; the other refusals stay.
  - Upstream's ART engine now runs `app-processes-check.sh`. There it leaves out what only the default engine does
    (the fork's jobs, peers, early notifications, identity at attach): `PROCESSES_CHECK_ART` in the script, `--ez art
    true` for the fixture. The default engine runs all of it.
  - The ART engine leaves no Binder folder under `/private/tmp` behind, however it ends. Since the sync to 1aeb571f4
    upstream does this itself (`ArtBinders`), so the fork's own cleanup in `art/Main.java` is gone;
    `scripts/art-processes-check.py` asserts it. `scripts/jsengine-check.py` without `--out` keeps its folder only when
    it failed. Both were found by `scripts/check-temp-files.py` (the fork's).
- Touches:
  - Upstream files changed:
    - `art/src/dev/apksim/art/Main.java`, `scripts/art-sandbox.sh`, `scripts/jsengine-check.py`
    - `native/devicepaths.c`, `native/elfloader.c`, `scripts/native-maps-check.c`
    - `runtime/src/main/java/dev/apksim/webview/JsSandbox.java`, `runtime/src/main/java/dev/apksim/webview/SupportLibGlue.java`, `runtime/src/main/java/dev/apksim/WebViews.java`,
      `runtime/src/main/java/dev/apksim/webview/WebViewShadows.java`, `runtime/src/main/java/dev/apksim/web/WebCookies.java`,
      `runtime/src/main/java/dev/apksim/ShadowSimCookieManager.java`
    - `scripts/check-engine-default.sh` (the fork's own), `scripts/app-processes-check.sh`, `scripts/art-processes-check.py`,
      `testapks/process-fixture/src/dev/apksim/processes/MainActivity.java` and its APK, built again
    - `scripts/native-loader-check.sh`: a run of the maps tests with `--proc-maps`, and the `OsEnvTest` that every run
      skipped
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt` and `ProcFilesTest.kt`
- Proof: `scripts/native-loader-check.sh` (it runs `ProcMapsTest` and the maps tests of `NativeLoaderTest`),
  `python3 scripts/jsengine-check.py`, and the proofs of `proc-self-maps.md`, `proc-self-smaps.md` and `upstream-9ea1631bc.md`.
  WebView data kept: an instance that stored a cookie and `localStorage` before the upgrade reads both after it, and
  after a backup and restore (checked by hand against 1b60e62cf).
- On upstream sync: when upstream's maps gains a new source of names, it must go through `maps_path`. Offer profiles on
  the fork's engine only once it keeps a store per profile.
- Depends on: `proc-self-maps.md`, `proc-self-smaps.md`, `webview-engine.md`, `upstream-9ea1631bc.md`.
