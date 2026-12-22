# The device names the ABI whose libraries it runs

- PR: #10
- Why: Robolectric's build.prop names 32-bit ARM ABIs only and leaves the VM's instruction set and
  `ApplicationInfo.primaryCpuAbi` unset. An app that looks for its own ABI at its start finds a device it does not run
  on, and stops ("No supported ABIs found on this device").
- Behavior to keep:
  - `Build.SUPPORTED_ABIS`, `SUPPORTED_64_BIT_ABIS`, `CPU_ABI`, `ro.product.cpu.abi`, `ro.product.cpu.abilist` and
    `ro.product.cpu.abilist64` name `HostOs.apkAbi`, already in `Application.attachBaseContext`.
  - No 32-bit ABI is named, as on a 64-bit-only device.
  - `ApplicationInfo.primaryCpuAbi` is set when the APK has libraries for it, and null for one without.
  - Native `__system_property_get`, `_find`, `_read` and `_read_callback` give the same names, on macOS and on Linux.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/DeviceIdentity.java`: new `cpu`
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: the call of `DeviceIdentity.cpu`
    - `runtime/src/main/java/dev/apksim/ElfLoader.java`: the names handed to the native shim
    - `runtime/src/main/java/dev/apksim/ShadowSimPackageParser.java`: `primaryCpuAbi`
    - `native/bionic.c`, `native/linux/bionic_linux.c`, `native/bionic_common.c`, `native/elfloader.h`: the property calls
    - `testapks/loader-fixture/loaderfixture.c` and the two `libloaderfixture.so` built from it
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeApp.kt`: keeps what attachBaseContext saw
    - `docs/internals/mac-window.md`, `docs/internals/native.md`
  - New files of the fork:
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DeviceAbiTest.kt`
- Proof: after `scripts/build.sh`, `scripts/build-native.sh`, `scripts/train.sh` and
  `(cd testapks/composeapp && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest)`, `scripts/native-loader-check.sh`
  passes and all 3 tests here pass, none skipped:

  ```bash
  ./apksim --instrument testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.DeviceAbiTest \
    testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: rebuild `libloaderfixture.so` with `testapks/loader-fixture/build.sh` rather than choosing one side's
  binary. Drop this change when upstream names the ABI itself and the proof still passes with this change's code removed
  (the tests stay).
- Depends on: none.
