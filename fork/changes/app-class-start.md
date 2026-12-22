# The app's first class runs in a process bound to the app

- PR: #24, on thuongtin/apksim
- Why: on a device the static initializer of an app's Application class runs once the process is bound to the app. Here it
  ran first of all, from Robolectric's lookup of the class: no data folder, no package, and
  `ActivityThread.mBoundApplication.info` was never set. An app that reads its APK's path there ended at launch.
- Behavior to keep:
  - The Application class is initialized when the Application is made, after the data slot is linked and the package
    manager has the app.
  - `ActivityThread.mBoundApplication.info` is the app's LoadedApk, and the package manager has the app, before its
    AppComponentFactory is made.
- Touches:
  - Upstream files changed:
    - `scripts/relocate-libs.java`: `patchAndroidTestEnvironment` calls `AppBinding`, and fails the build when the places
      are not found
    - `scripts/slot-check.sh`: what the static initializer reads
    - `runtime/src/main/java/dev/apksim/AppDataSlot.java`: `packageInstalled` is called by `AppBinding`
    - `runtime/src/main/java/dev/apksim/serve/Warmer.java`, `runtime/src/main/java/dev/apksim/serve/Session.java`: comments
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeApp.kt`: reads the bound app in its static
      initializer
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeAppComponentFactory.kt`: the same in its own
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/SlotStateActivity.kt`: shows it
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/InstallPermissionsTest.kt`: the same in a test
      run
    - `docs/internals/storage-and-device.md`: the entry about it
    - `website/docs/devices-and-launch-options.md`: what reads a `--data-file`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/AppBinding.java`: finds the class, sets the LoadedApk, adds the package
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/BoundApp.kt`: what those initializers read
- Proof: after `scripts/build.sh` and building the test app:

  ```bash
  scripts/slot-check.sh testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk /tmp/slot-check
  ```
- On upstream sync: drop this change when upstream passes the proof without it (the test app's part of it stays).
- Depends on: #23, whose slot is what the initializer reads.
