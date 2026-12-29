# An Application's constructor may ask for disk space and switch Wi-Fi, and the Galaxy A56 is 450 dpi

- PR: #32
- Why: `RuntimeEnvironment.getApplication()` makes the Application when there is none, so `StatFs("/data")` or
  `WifiManager.setWifiEnabled` in an Application's constructor called that constructor again until the stack overflowed.
  The Galaxy A56's density was a guess, 420; the device's is 450. `scripts/bench.py` waited for the wrong standby when
  `APKSIM_HOME` was set, so it could not time a warm launch.
- Behavior to keep:
  - `StatFs` of a device's path that the Mac does not have (`/data`, `/system`...) answers in an Application's constructor, with the
    space it gives later.
  - `WifiManager.setWifiEnabled` in the constructor switches Wi-Fi, and `onCreate` sees it: the sticky broadcast, the
    `wifi_on` setting and ConnectivityManager.
  - `--device galaxy-a56` is 1080x2340 px at 450 dpi, 384x832 dp, in the runtime, in `apksim avd` and in the manager app's list.
  - `scripts/bench.py N APK --warm` works with `APKSIM_HOME` set.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/ShadowSimStatFs.java`: `restat`, `dataFolder`
    - `runtime/src/main/java/dev/apksim/Radios.java`: `setWifi`, `activeType`
    - `runtime/src/main/java/dev/apksim/DeviceProfile.java`: the preset (in `Device.java` before upstream moved it)
    - `scripts/avd.sh`: `lcd_for`
    - `manager/Sources/ManagerCore/Model.swift`: the A56 in `DeviceProfile.all`
    - `manager/Tests/ManagerCoreTests/DeviceSearchTests.swift`: its density
    - `manager/Tests/ManagerCoreTests/Samples/presets.json`: its density
    - `manager/Tests/ManagerCoreTests/Samples/show-preset.json`: its density
    - `manager/Tests/ManagerCoreTests/Samples/twins.json`: its density
    - `scripts/bench.py`: `state_folder`, `standby_socket`
    - `scripts/display-size-check.py`: 1080x2340 px at 420 dpi by itself, as the A56 no longer rounds
    - `testapks/composeapp/device-probe-known.tsv`: two WebView lines, no differences since the WebView engine
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/HarnessRunner.kt`, `DeviceStateTest.kt`,
      `RadiosTest.kt`
    - `runtime/src/main/java/dev/apksim/DisplayPixels.java`: a comment
    - `runtime/src/main/java/org/robolectric/shadows/ShadowSimDisplayManagerGlobal.java`: a comment
    - `website/docs/devices-and-launch-options.md`: the A56's row
    - `docs/internals/device-profiles.md`, `host.md`, `scripts-docs-ci.md`, `storage-and-device.md`
    - `.claude/rules/runtime.md`: which of the two a shadow reads
- Proof: after `scripts/build.sh`, `scripts/train.sh` and
  `(cd testapks/composeapp && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest)`:

  ```bash
  ./apksim --instrument testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.DeviceStateTest,dev.apksim.composeapp.RadiosTest \
    testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  python3 scripts/display-size-check.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  APKSIM_HOME=$(mktemp -d) python3 scripts/bench.py 2 testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk --warm --headless
  (cd manager && swift test)
  ```
- On upstream sync: keep the field `RuntimeEnvironment.application` where upstream's code still calls `getApplication()`. If
  upstream gives the A56 another density, its source decides; ours is in `docs/internals/device-profiles.md`.
- Depends on: `device-pixels-and-named-slot.md`, `webview-engine.md`
