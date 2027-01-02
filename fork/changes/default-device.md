# A launch without a named device is apksim's own device, not "robolectric"

- PR: #180 and the data folder's name after it, on thuongtin/apksim
- Why: an app's server listed an instance of the default device as "robolectric": without `--device galaxy-a56` or another
  device of the table, `Build`, the system properties, `http.agent`, WebView's user agent and Settings' device name had Robolectric's
  values, next to the Mac's processors and heap, while `getprop` and adb's banner said something else again.
- Behavior to keep:
  - Every launch without a device of the table (`phone`, `tablet`, `foldable`, `desktop`, `tv`, `watch-*`, `auto`, a size) is the device of its kind in
    `devices.tsv`'s `+apksim-*` groups, on both engines: the same in `Build`, `SystemProperties`, native code, `getprop`, adb's
    banner, `http.agent`, WebView's user agent and Settings, with its processors, memory, heap limits (the numbers an app reads: the JVM's own heap is not
    limited to them) and battery.
  - No device information an app or adb reads says "robolectric". Values go in the table, not in code. The folders the app is given on the default
    engine (`<state>/tmp/<pid>/device-...`) do not say it either, and `System.getProperty` gives null for the engine's `robolectric.*`.
    What names the engine is left in `System.getProperties()`, which still lists those properties (Robolectric reads some of them at
    every relayout and PixelCopy, and an app's other processes are started with them), and in stack traces, and in the paths of
    the Mac's libraries that `--proc-maps` (off by default) would list.
  - A WebView's `navigator.hardwareConcurrency` is the same number of processors, for named devices too: pages and frames on both engines, workers on the Chromium
    engine only (WebKit gives no way to say it). A service worker that starts again is told again and let go: one that is not hangs every page of its site.
  - It has no fingerprint (`Build.FINGERPRINT` is "unknown") and claims no maker's product.
  - `--build`, `--prop` and `--device-profile` win over it. `android_id`, the serial, the phone identity and the data of an
    instance do not depend on it.
  - Test runs (`--instrument`) keep `robolectric` on the default engine, and a fingerprint that starts with `apksim/standalone/` on ART.
  - On ART, `Build` has every field of API 37: `STRONGBOX_MANUFACTURER` was missing, and an app that read it stopped.
  - On ART, `os.version` is what `uname` says, and libraries that the Mac's processor runs count the device's processors and memory, not the Mac's.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/AdbShell.java`: `props`
    - `art/src/dev/apksim/art/DeviceIdentity.java`, `BuildProperties.java`, `ArtProps.java`, `AndroidContext.java`: `Build` and the properties
    - `art/src/dev/apksim/art/ArmLibc.java`, `ArmSystemFiles.java`, `ArtProc.java`, `GuestOs.java`, `GuestSystem.java`, `Processes.java`: the
      processors, memory and heap
    - `art/src/dev/apksim/art/ArmHost.java`, `HostBridge.java`, `HostArm.java`, `GuestNatives.java`, `native/artbridge.c`: the same for libraries run natively
    - `art/src/dev/apksim/art/AdbShell.java`, `AdbServer.java`: `getprop`, the banner
    - `art/src/dev/apksim/art/Main.java`, `InstrumentationRun.java`, `ArtProcesses.java`: `DeviceIdentity.describe` once the launch's device is known
    - `art/kit/src/android/os/SystemProperties.java`, `art/kit/kit.sha256`, `art/res/dev/apksim/art/kit.dex`: no names of its own
    - `art/test/dev/apksim/art/ArmLibcTest.java`, `BuildPropertiesTest.java`, `NativeParityTest.java`
    - `scripts/build-art.sh`, `scripts/build-art.ps1`, `scripts/ci-changes.sh`: the table in the engine
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeApp.kt`
    - `scripts/relocate-libs.java`: `patchTempDirectory`, the name of Robolectric's temporary folder
    - `runtime/src/main/java/dev/apksim/AppProperties.java`, `FastNativeLoader.java`, `SimRunner.java`: the `robolectric.*` properties
    - `testapks/composeapp/device-probe-art-known.tsv`, `testapks/composeapp/device-probe-known.tsv`
    - `website/docs/devices-and-launch-options.md`, `website/docs/adb-device.md`, `website/pages/limitations.md`, `docs/baseline-profile.md`, `docs/art.md`, `docs/internals/`
    - `runtime/src/main/resources/dev/apksim/devices.tsv`, `runtime/src/main/java/dev/apksim/DeviceFigures.java`, `DeviceIdentity.java`
    - `runtime/src/main/java/dev/apksim/WebViews.java`, `runtime/src/main/java/dev/apksim/web/WebEngine.java`, `runtime/src/main/java/dev/apksim/web/WebPage.java`,
      `runtime/src/main/java/dev/apksim/webview/PageScripts.java`, `runtime/src/main/java/dev/apksim/webview/Mac.java`,
      `art/src/dev/apksim/webview/Mac.java`, `art/src/dev/apksim/art/Web.java`: `navigator.hardwareConcurrency`
    - `scripts/webview-engine-check.py`
    - `scripts/check-device-identity.py`, `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/DeviceTable.java`
    - `runtime/src/main/java/dev/apksim/TempFolders.java`
    - `art/src/dev/apksim/art/OwnDevice.java`
- Proof: after `scripts/build.sh`, `scripts/build-art.sh` and `(cd testapks/composeapp && ./gradlew :app:assembleDebug)`:

  ```bash
  python3 scripts/check-device-identity.py --defaults-only
  scripts/webview-engine-check.sh   # shared and service workers
  ```
- On upstream sync: a new surface that tells of the device takes its value from the table, on both engines. A new `android-all` has another
  `build.prop`: the check says which of `+apksim`'s three `framework` lines to change. A new framework field of `Build` needs a value
  in `AndroidContext` on ART.
- Depends on: `device-identity.md`, `device-values.md`
