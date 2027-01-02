# The engine's switches are hidden from the other ways to a property too

- PR: #190 on thuongtin/apksim
- Why: `System.getProperty` gave app code null for `robolectric.*`, but `System.getProperties()`, `Boolean.getBoolean`,
  `Integer.getInteger`, `Long.getLong` and what `System.setProperty` returned still gave the engine's values.
- Behavior to keep:
  - Outside test runs none of those, nor `System.clearProperty`'s return, nor `System.getProperties()` (`stringPropertyNames`,
    `entrySet`, `list`, `store`, `storeToXML`), has a value of the engine's.
  - They agree with `System.getProperty` about the other properties apksim answers for Android.
  - App writes through `System.setProperty`, `System.getProperties()` and `System.setProperties(p)` round-trip properly
    (including setting a shadowed key to the same value as the host), while never mutating or clearing host `robolectric.*`
    or fixed ART keys (`os.name`, etc.) in the host JVM.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `readsProperties`
    - `runtime/src/main/java/dev/apksim/AppProperties.java`: filtered `Properties` view, `setProperties`, overlay for shadowed keys, fixed ART protection
    - `scripts/check-device-identity.py`, `scripts/run-quick-checks.py`, `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`
    - `docs/internals/device-profiles.md`
  - New files of the fork:
    - `scripts/check-app-properties.py`
- Proof: after `scripts/build.sh`, `scripts/build-art.sh` and `(cd testapks/composeapp && ./gradlew :app:assembleDebug)`:

  ```bash
  python3 scripts/check-app-properties.py
  python3 scripts/check-device-identity.py --defaults-only
  ```
- On upstream sync: drop this change when upstream passes the proof without it (the test app's part of it stays).
  Reflection and JNI still reach the host's `System` directly.
- Depends on: #187.
