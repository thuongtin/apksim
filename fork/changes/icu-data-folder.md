# ICU's data file is where a device has it

- PR: none yet, on thuongtin/apksim
- Why: a device has `icudtNNl.dat` in `/apex/com.android.i18n/etc/icu`, and `/system/usr/icu` is a link to it. WCDB, a
  SQLite build of several large apps, lists that folder at every open to learn ICU's version; without it no database opened
  ("failed to load ICU library").
- Behavior to keep:
  - Both folders have the framework's own data file, named by its ICU version, as a regular file; read-only on a Mac.
  - Made at the first call on either path, so a launch that never looks pays nothing.
- Touches:
  - Upstream files changed:
    - `native/devicepaths.c`: `icu_path`, `icu_ready`
    - `runtime/src/main/java/dev/apksim/DevicePaths.java`: `icu`
    - `testapks/loader-fixture/icufixture.c` and its libraries, `IcuFixture.kt`, `NativeLoaderTest.kt`
    - `docs/internals/native.md`, `storage-and-device.md`
- Proof: `NativeLoaderTest.theIcuDataIsInItsFolder`
- On upstream sync: drop it when upstream's `devicepaths.c` answers the two folders and passes the proof.
- Depends on: none.
