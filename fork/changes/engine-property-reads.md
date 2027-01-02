# The engine's switches are hidden from the other ways to a property too

- PR: #190 and #193 on thuongtin/apksim
- Why: `System.getProperty` gave app code null for `robolectric.*`, but `System.getProperties()`, `Boolean.getBoolean`,
  `Integer.getInteger`, `Long.getLong` and what `System.setProperty` returned still gave the engine's values.
- Behavior to keep:
  - Outside test runs none of those, nor `System.clearProperty`'s return, nor `System.getProperties()` (`stringPropertyNames`,
    `entrySet`, `list`, `store`, `storeToXML`), has a value of the engine's.
  - They agree with `System.getProperty` about the other properties apksim answers for Android.
  - App writes through `System.setProperty` and `System.getProperties()` round-trip (including setting a shadowed key to
    the same value as the host), while never mutating or clearing host `robolectric.*` or fixed ART keys (`os.name`, etc.)
    in the host JVM.
  - `System.setProperties` replaces the app's set and putting the old object back restores its content; the host keeps
    its own keys meanwhile.
  - While a set is replaced, the host reads back its own writes and clears, and does not see a value the app cleared.
  - In test runs (`--instrument`) reads, writes, clears and `getProperties()` all go to `System`'s own properties (by
    name, fixed and desktop keys and an unset `user.home`/`user.dir` still answer as Android).
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `readsProperties`
    - `runtime/src/main/java/dev/apksim/AppProperties.java`: filtered `Properties` views, `setProperties`, overlay for shadowed keys, fixed ART protection
    - `scripts/check-device-identity.py`, `scripts/run-quick-checks.py`, `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`
    - `docs/internals/device-profiles.md`
  - New files of the fork:
    - `scripts/check-app-properties.py`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/SystemPropertiesTest.kt`
- Proof: after `scripts/build.sh`, `scripts/build-art.sh` and `(cd testapks/composeapp && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest)`:

  ```bash
  python3 scripts/check-app-properties.py
  python3 scripts/check-device-identity.py --defaults-only
  ./apksim --headless --instrument testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.SystemPropertiesTest testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: drop this change when upstream passes the proof without it (the test app's part of it stays).
  Reflection and JNI still reach the host's `System` directly.
- Depends on: #187.
