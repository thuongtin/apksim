# The engine's switches are hidden from the other ways to a property too

- PR: #PRNUM on thuongtin/apksim
- Why: `System.getProperty` gave app code null for `robolectric.*`, but `Boolean.getBoolean`, `Integer.getInteger`,
  `Long.getLong` and what `System.setProperty` returned still gave the engine's values.
- Behavior to keep:
  - Outside test runs none of those, nor `System.clearProperty`'s return, has a value of the engine's.
  - They agree with `System.getProperty` about the other properties apksim answers for Android.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `readsProperties`
    - `runtime/src/main/java/dev/apksim/AppProperties.java`: the JDK's methods over `getProperty`
    - `scripts/check-device-identity.py`, `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`
    - `docs/internals/device-profiles.md`
- Proof: after `scripts/build.sh`, `scripts/build-art.sh` and `(cd testapks/composeapp && ./gradlew :app:assembleDebug)`:

  ```bash
  python3 scripts/check-device-identity.py --defaults-only
  ```
- On upstream sync: drop this change when upstream passes the proof without it (the test app's part of it stays).
  `System.getProperties()` and reflection still give the engine's.
- Depends on: #187.
