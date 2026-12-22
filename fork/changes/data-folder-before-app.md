# The app's data folder is there before the app

- PR: #23, on thuongtin/apksim
- Why: on a device an app's data folder, /sdcard and settings are there before its process starts. A running instance put
  them in place just before `Application.onCreate`: what the app had written until then (constructor,
  `attachBaseContext`) was deleted, what its last launch had left could not be read there, and a thread of the app still
  writing in the folder ended the launch.
- Behavior to keep:
  - The slot is taken and linked before the app's Application or its `AppComponentFactory` is made.
  - What `attachBaseContext` writes is in the folder in `onCreate` and at the next launch.
  - `attachBaseContext` reads the slot's settings and /sdcard, `--setting`, `--sdcard-file`, `--data-file` and `--sysfs`.
  - `attachBaseContext` finds the app's ANDROID_ID, its normal permissions granted and no all-files access, in test runs
    too; the package manager answers about the app's own package before its Application is attached, or made.
  - Test runs and a standby's warm-up take no slot.
- Touches:
  - Upstream files changed:
    - `scripts/relocate-libs.java`: `patchAndroidTestEnvironment` calls `AppDataSlot`
    - `runtime/src/main/java/dev/apksim/Host.java`: `usePersistentDataDir` moved to `AppDataSlot`
    - `runtime/src/main/java/dev/apksim/SlotDevice.java`: what needs the Application is `applicationMade`
    - `runtime/src/main/java/dev/apksim/TestActivities.java`: calls it before `onCreate`
    - `runtime/src/main/java/dev/apksim/InstallState.java`: what an install leaves is `beforeApplication`; a test's seeds, in two calls
    - `runtime/src/main/java/dev/apksim/MediaStoreProvider.java`: the same for the storage of a test's setup
    - `runtime/src/main/java/dev/apksim/DataSeeds.java`: a comment
    - `runtime/src/main/java/dev/apksim/SysFiles.java`: a comment
    - `runtime/src/main/java/dev/apksim/serve/Session.java`: a comment
    - `runtime/src/main/java/dev/apksim/serve/Warmer.java`: a comment
    - `apksim`: a comment
    - `scripts/avd.sh`: a comment
    - `scripts/slot-check.sh`: what `attachBaseContext` reads and writes
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeApp.kt`: notes what it finds in `attachBaseContext`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/SlotStateActivity.kt`: shows it, in smaller text
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/AndroidIdTest.kt`: the id in `attachBaseContext`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/InstallPermissionsTest.kt`: the app's own
      package before it is attached
    - `runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`: knows the app's package without its
      Application
    - `runtime/src/main/java/dev/apksim/SdcardSeeds.java`: a comment
    - `website/docs/devices-and-launch-options.md`: when `--data-file` is written
    - `docs/internals/storage-and-device.md`: the entry about it
    - `docs/internals/mac-window.md`: when the slot is taken
    - `docs/internals/adb.md`: the class's name
    - `docs/beam.md`: which app code can print before the slot's line
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/AppDataSlot.java`: takes the slot and links the folder
- Proof: after `scripts/build.sh` and building the test app:

  ```bash
  scripts/slot-check.sh testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk /tmp/slot-check
  ```
- On upstream sync: drop this change when upstream passes the proof without it (the test app's part of it stays).
- Depends on: #13 and #17, for changes in the same places (`ShadowSimPackageManager.java`, `scripts/relocate-libs.java`).
