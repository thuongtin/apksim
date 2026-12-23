# An app's own JNI function table on a thread

- PR: #62, on thuongtin/apksim
- Why: an app may point a thread's `JNIEnv` at a function table of its own, as the JNI monitor in a large messaging app
  does during its start. apksim's C code then called the app's variadic function in the Mac's calling convention, and the
  process died of SIGSEGV (exit 134).
- Behavior to keep:
  - apksim's variadic JNI calls made on an app's thread go through the JVM's table, never through `*env`: the class lookup
    of `FindClass` during `JNI_OnLoad`, and the `ATrace_*` functions.
  - The app's table sees its own calls alone, as on a device.
- Touches:
  - Upstream files changed:
    - `native/jnibridge.c`, `native/linux/jnibridge_linux.c`: `s_find_class`; the Linux one keeps the JVM's table
    - `native/atrace.c`: every call after `atrace_init`
    - `testapks/loader-fixture/build.sh`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`
    - `docs/internals/native.md`, `docs/internals/instrumentation-tests.md`
  - New files of the fork:
    - `testapks/loader-fixture/hookedjnifixture.c` and its two built libraries
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/HookedJniFixture.kt`
- Proof:

  ```bash
  scripts/native-loader-check.sh
  ```
- On upstream sync: a new variadic JNI call in `native/` goes through the saved table; this lists the ones
  that do not: `rg -n '\(\*env\)->(Call\w*Method|NewObject)\(' native`. Drop this change when upstream passes the proof without it (the fixture stays).
- Depends on: none.
