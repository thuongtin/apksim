# The framework finds the time zone module's files

- PR: #60, on thuongtin/apksim
- Why: `new android.text.format.Time()` threw a NullPointerException and `TimeUtils.getTimeZone` an UnsatisfiedLinkError,
  because the framework's readers found no tzdata, could not have read it, and could not log that. A large messaging app
  exited at its launch for it.
- Behavior to keep: `Time`, `TimeUtils.getTimeZone`, `getTimeZoneIdsForCountryCode` and `getTimeZoneDatabaseVersion` work
  from the files in the framework jar, copied out when first asked for. The copies go to the process's scratch folder even
  when the app has changed `java.io.tmpdir` (#65).
- Touches:
  - Upstream files changed:
    - `docs/internals/robolectric-overrides.md`: how, and what is not done
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: upstream's row for `ShadowSimTimeCalculator` is not there
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/TimeZoneData.java`: copies a file out of the framework jar
    - `runtime/src/main/java/com/android/i18n/timezone/TimeZoneDataFiles.java`: the paths
    - `runtime/src/main/java/com/android/i18n/timezone/internal/MemoryMappedFile.java`: reads through a ByteBuffer
    - `runtime/src/main/java/com/android/i18n/util/Log.java`: writes to logcat
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/TimeZoneDataTest.kt`: the tests
- Proof: `TimeZoneDataTest`, and upstream's `LegacyTimeTest`, in the test app:

  ```bash
  python3 scripts/instrument.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk \
    testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.TimeZoneDataTest,dev.apksim.composeapp.LegacyTimeTest
  ```
- On upstream sync: when upstream reads the files itself, keep upstream's if the proof still passes. At a framework
  upgrade compare the three copied classes with the new framework's: a method added there is missing here.
  Upstream's `ShadowSimTimeCalculator` (the sync to e03403db) gave `Time` zone data made from ICU4J instead. It was left
  out: the fork's files are the framework's own tzdata, and serve `TimeUtils` too.
