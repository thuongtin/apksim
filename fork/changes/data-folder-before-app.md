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
  - Upstream's permission checks (upstream 1060) answer before the Application is made, by its grants, and never make it:
    `RuntimeEnvironment.getApplication()` there recursed until the stack ended, in every test after the first one that used
    telephony, and made a second Application when the first's constructor asked the Bluetooth adapter. The same between
    the Application's constructor and its `super.attachBaseContext`, where it is there but throws at every question.
  - Upstream's `<property>` queries (`getProperty`, `queryApplicationProperty` and the others) answer there too, with
    what the manifest says.
  - Test runs and a standby's warm-up take no slot.
- Touches:
  - Upstream files changed:
    - `scripts/relocate-libs.java`: `patchAndroidTestEnvironment` calls `AppDataSlot`
    - `runtime/src/main/java/dev/apksim/Host.java`: `usePersistentDataDir` moved to `AppDataSlot`
    - `runtime/src/main/java/dev/apksim/SlotDevice.java`: what needs the Application is `applicationMade`
    - `runtime/src/main/java/dev/apksim/TestActivities.java`: calls it before `onCreate`
    - `runtime/src/main/java/dev/apksim/InstallState.java`: what an install leaves is `beforeApplication`; a test's seeds, in two calls
    - `runtime/src/main/java/dev/apksim/PermissionGuards.java`: `context`, `granted`, `targetSdk` and `packageName` before the app
    - `runtime/src/main/java/dev/apksim/Bluetooth.java`: the adapter's checks and `enable`/`disable` ask `PermissionGuards.context()`
    - `runtime/src/main/java/dev/apksim/ble/Ble.java`: `app`, `target` and `neverForLocation`, the same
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
      package before it is attached; telephony with a granting install, in two tests
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/BluetoothTest.kt`: the adapter asked in an
      Application's constructor
    - `runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`: knows the app's package without its
      Application, and answers `<property>` queries without it
    - `runtime/src/main/java/dev/apksim/ManifestProperties.java`: opens the APK when the Resources it gets are without it
    - `runtime/src/main/java/dev/apksim/ShadowSimUiAutomation.java`: `revokeRuntimePermission` asks the system context
    - `testapks/composeapp/app/src/main/AndroidManifest.xml`: a `<property>` for the test
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/HarnessRunner.kt`: `onNextAttach`
    - `docs/internals/instrumentation-tests.md`: which context the checks ask
    - `runtime/src/main/java/dev/apksim/SdcardSeeds.java`: a comment
    - `website/docs/devices-and-launch-options.md`: when `--data-file` is written
    - `docs/internals/storage-and-device.md`: the entry about it
    - `docs/internals/mac-window.md`: when the slot is taken
    - `docs/internals/adb.md`: the class's name
    - `docs/beam.md`: which app code can print before the slot's line
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/AppDataSlot.java`: takes the slot and links the folder
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/BeforeApplicationTest.kt`: what a constructor
      and an unattached Application are answered
- Proof: after `scripts/build.sh` and building the test app:

  ```bash
  scripts/slot-check.sh testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk /tmp/slot-check
  A=testapks/composeapp/app/build/outputs/apk
  python3 scripts/instrument.py $A/debug/app-debug.apk $A/androidTest/debug/app-debug-androidTest.apk --grant-permissions \
    -e permissions grant -e class dev.apksim.composeapp.InstallPermissionsTest
  python3 scripts/instrument.py $A/debug/app-debug.apk $A/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.BluetoothTest,dev.apksim.composeapp.BeforeApplicationTest
  ```
- On upstream sync: drop this change when upstream passes the proof without it (the test app's part of it stays).
  Upstream e325e7cb attaches its slot and device identity before `attachBaseContext` too (`b36860d6d`, its
  `AppCallbacks.prepareBeforeAttach`). The merge takes its persistent install times and the stamping at attach; the slot
  itself stays `AppDataSlot`'s, and app-ops stay where the fork has them, as upstream's way does not cover what
  "Behavior to keep" lists.
  Upstream 701b4e72 reads the app's own locale from the slot before the Application (`SlotDevice.launchAppLocale`): its
  `Host.usePersistentDataDir` is not taken (`AppDataSlot` does that work, with upstream's AVD wipe marker), and its
  `Storage.peekDataDir` finds a slot by name (`--data-slot`) and asks `SlotLock.held` instead of opening a lock in the
  slot. `scripts/check-launch-locale.sh` passes.
- Depends on: #13 and #17, for changes in the same places (`ShadowSimPackageManager.java`, `scripts/relocate-libs.java`).
