# Native code reads the Android version from the system properties

- PR: #40, on thuongtin/apksim
- Why: `__system_property_get("ro.build.version.sdk")` gave nothing unless `APKSIM_AAUDIO=1` was set, so libraries took the
  device for an Android of level 0. One that several large apps load at their start ends the process below level 28.
- Behavior to keep:
  - `ro.build.version.sdk`, `.codename`, `.release`, `.release_or_codename`, `.preview_sdk` and `.security_patch` are what
    `Build.VERSION` says, with a named device and without, with AAudio and without, for `__system_property_get`, `_find`,
    `_read` and `_read_callback`. `.release_or_codename` is the release, as in `getprop`.
  - One the device's profile leaves empty (the security patch of a model code nobody measured) is absent for native code, as
    for `SystemProperties` and `getprop`: never `Build`'s "unknown".
  - `android_get_device_api_level` reads the same property, as bionic's does.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/ElfLoader.java`: `device()` always hands the version properties over
    - `native/bionic_common.c`: SDK 37 in `properties[]` until that table comes, `bionic_api_level`
    - `native/bionic.c`, `native/linux/bionic_linux.c`, `native/elfloader.h`: both shims use it; the AAudio-only answer is gone
    - `testapks/loader-fixture/loaderfixture.c`: `check_properties`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/libloaderfixture.so`:
      the fixture, built again
    - `scripts/aaudio-launch-check.sh`: the level is there without AAudio too
    - `scripts/check-device-catalog.py`: a launch as a model code that was not measured
    - `docs/internals/device-catalogue.md`: that launch
    - `docs/internals/native.md`, `website/pages/limitations.md`: the properties, and `APKSIM_AAUDIO`
- Proof: `NativeLoaderTest.systemPropertiesFindAndReadBack` (`scripts/native-loader-check.sh`), `scripts/aaudio-launch-check.sh`,
  `scripts/check-device-catalog.py --apk`
- On upstream sync: when upstream gives the level without AAudio, take its way and keep the fixture's check. Build the fixture from
  the merged source again rather than choosing one side's `.so`.
- Depends on: none.
