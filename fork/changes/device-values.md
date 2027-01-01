# A device's battery and panel are one number each, and an app is refused the serial

- PR: #30
- Why: a device-information app saw Apple as the maker of the Pixel 10 Pro Fold's processors, a battery of 2 mAh or
  4,000 mAh depending on how it asked, and the serial number, which Android 10 and later refuse to ordinary apps.
- Behavior to keep:
  - A named device whose processors' parts are not known has no implementer, variant, part or revision line in
    `/proc/cpuinfo`, and never the Mac's, as a launch without a device has none.
  - `BatteryManager` and `PowerProfile` give the same capacity, with a named device, without one and in test runs.
  - A catalogue device has its battery, refresh rate and panel size from a source with a licence that allows it, written
    down with repository, commit and file; every other device has the same default, which `apksim devices show` marks
    `assumed: not a figure of this device`.
  - `Build.getSerial()` throws a `SecurityException` for an ordinary app, `Build.SERIAL` is "unknown" for one that targets
    28 or more, and `ro.serialno` reads empty in the app. `adb shell getprop ro.serialno` has the serial.
- Touches:
  - Upstream files changed:
    - `native/devicepaths.c`: `/proc/cpuinfo`
    - `runtime/src/main/java/dev/apksim/DeviceIdentity.java`: `serialIfKnown`, and `Build.SERIAL` by target SDK
    - `runtime/src/main/java/dev/apksim/AdbShell.java`: `getprop`'s serial
    - `runtime/src/main/java/dev/apksim/ShadowSimBatteryManager.java`, `SimRunner.java`: `batteryMah`, the `Build` shadow
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DeviceIdentityTest.kt`, `Target28Test.kt`
    - `testapks/composeapp/app/src/t28/AndroidManifest.xml`: `READ_PHONE_STATE`
    - `testapks/composeapp/device-probe-known.tsv`: the serial is no longer a known difference
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeApp.kt`: the serial asked for in the constructor
    - `apksim`: a comment
    - `docs/internals/mac-window.md`, `storage-and-device.md`, `scripts-docs-ci.md`, `THIRD-PARTY-NOTICES.md`, `licenses/components.tsv`
    - `website/docs/devices-and-launch-options.md`, `website/pages/limitations.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/ShadowSimBuild.java`
    - `scripts/device-figures.py`, `scripts/device-figures.tsv`
- Proof: after `scripts/build.sh`, `scripts/build-native.sh`, `scripts/train.sh` and
  `(cd testapks/composeapp && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest)`:

  ```bash
  python3 scripts/check-device-identity.py
  python3 scripts/check-device-catalog.py --apk testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  python3 scripts/device-figures.py check 20
  ./apksim --instrument testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.DeviceIdentityTest \
    testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: a new way for an app to ask for the battery takes `DeviceFigures.batteryMah`, and one that tells the serial
  goes through `ShadowSimBuild`. Keep `Build.SERIAL` out of `Build` for targets of 28 and more if upstream sets it again.
- Depends on: `device-identity.md`, `device-catalogue.md`
