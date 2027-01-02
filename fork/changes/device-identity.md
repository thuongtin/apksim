# A named device says it is that device

- PR: #19
- Why: `--device galaxy-a56` changed only the screen: `Build` read "robolectric", with the Mac's processors and heap, so
  two instances were the same device to an app. And ordinary app code read a desktop JVM's `java.*` properties, which
  made a large chat app pick the wrong classes for its native code and crash.
- Behavior to keep:
  - The device's identity and hardware are written in one place, `devices.tsv`, each value with its basis and source.
    What was not found has no value, and a fingerprint is only ever a whole one of the running Android release.
  - `Build`, `SystemProperties`, native `__system_property_get` and `getprop` agree, already in
    `Application.attachBaseContext`, in cold and warm launches.
  - `--build` and `--device-profile` win over the device, on every one of those surfaces.
  - The named device's own pixels (#4) and xdpi/ydpi are there from `attachBaseContext` on, and after a rotation or a theme change.
  - Processors, memory, heap limits, battery capacity, refresh rate and xdpi/ydpi are the device's in Java, native code,
    `/proc` and `/sys`.
  - Every `--instrument` run keeps the identity and hardware figures it had. A launch without a named device is apksim's
    own (`default-device.md`). The other changes for every launch are the `java.*` properties and `Os.uname`, which answered null, and those of
    `device-values.md` (the serial, and `PowerProfile`'s battery).
  - App code reads ART's `java.*` properties on every device ("The Android Project"); Objenesis, Mockito, Byte Buddy and
    MockK read the JVM's.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/DeviceIdentity.java`: `beforeApplication`, `properties`, `apply`
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: the calls of it, `forLaunch`, the `PowerProfile` shadow
    - `runtime/src/main/java/dev/apksim/AppProperties.java`: ART's values
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `System.getProperty` and `Runtime`'s four methods
    - `runtime/src/main/java/dev/apksim/DisplayPixels.java`, `DeviceControls.java`: `launching`, and the panel's xdpi and
      ydpi after a change of display
    - `runtime/src/main/java/org/robolectric/shadows/ShadowSimDisplayManagerGlobal.java`: the display's mode and xdpi/ydpi
    - `runtime/src/main/java/dev/apksim/ShadowSimActivityManager.java`, `ShadowSimBatteryManager.java`,
      `ShadowSimPackageParser.java`, `SimServices.java`: memory, battery, `largeHeap`, the kernel's version
    - `runtime/src/main/java/dev/apksim/ElfLoader.java`, `DevicePaths.java`, `LocalSockets.java`: what native code is told
    - `runtime/src/main/java/dev/apksim/AdbShell.java`, `AdbServer.java`: `getprop`, `uname`, the banner
    - `runtime/src/main/java/dev/apksim/Device.java`: `token`, the name in those
    - `native/bionic.c`, `native/bionic_common.c`, `native/bionic_sys.c`, `native/devicepaths.c`, `native/elfloader.h`,
      `native/linux/bionic_linux.c`: `bionic_device`, `sysconf`, `uname`, `cpufreq`
    - `scripts/run-quick-checks.py`, `docs/stub-census.tsv`, `scripts/native-census.tsv`,
      `native/native_census.h` (made from it), `THIRD-PARTY-NOTICES.md`, `licenses/components.tsv`
    - `testapks/loader-fixture/loaderfixture.c`, `testapks/loader-fixture/processorfixture.c` and the two
      `libloaderfixture.so` built from the first
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeApp.kt`, `LoaderFixture.kt`: the probe's calls
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`,
      `ProcFilesTest.kt`, `CaFolderTest.kt`, `WebViewPageTest.kt`: read the real `os.name`
    - `docs/internals/` (nine files) and `AGENTS.md`: notes that point at the new page
    - `website/docs/devices-and-launch-options.md`, `website/pages/limitations.md`
  - New files of the fork:
    - `runtime/src/main/resources/dev/apksim/devices.tsv`
    - `runtime/src/main/java/dev/apksim/DeviceFigures.java`, `AppRuntime.java`, `ShadowSimPowerProfile.java`
    - `scripts/check-device-identity.py`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/RuntimeNamesTest.kt`
    - `docs/internals/device-profiles.md`
- Proof: after `scripts/build.sh`, `scripts/build-native.sh`, `scripts/train.sh` and
  `(cd testapks/composeapp && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest)`:

  ```bash
  python3 scripts/check-device-identity.py
  ./apksim --instrument testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.RuntimeNamesTest \
    testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: upstream 1140 gives every launch its screen before `attachBaseContext`; the fork keeps that in
  `SimRunner.forLaunch`, by way of `DisplayPixels.launching` so that the pixels are exact. A test upstream adds that asks
  `System.getProperty("os.name")` for the Mac gets "Linux" here: use `System.getProperties().getProperty`. A new surface that tells of the device (a property, a `/proc` file, a shadow) takes its value from
  `DeviceFigures` or `DeviceIdentity.properties`, not from a constant of its own. When the Android release changes, every
  fingerprint and build value in `devices.tsv` is of the old one: look them up again or mark them `unpublished`.
  Rebuild `libloaderfixture.so` with `testapks/loader-fixture/build.sh`.
- Depends on: `device-abi.md`
- Upstream 0.106.0 (merged at b981cb81) answers `java.runtime.name` with "Android Runtime" through a
  `getHostProperty` rewrite of its own. Not taken: `AppProperties` already gives app code every ART value, and
  upstream's `RuntimeNameTest` passes with it.
