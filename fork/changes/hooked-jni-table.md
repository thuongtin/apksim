# An app's own JNI function table on a thread

- PR: #62, on thuongtin/apksim
- Why: an app may point a thread's `JNIEnv` at a function table of its own, as the JNI monitor in a large messaging app
  does during its start. apksim's C code then called the app's variadic function in the Mac's calling convention, and the
  process died of SIGSEGV (exit 134).
- Behavior to keep:
  - apksim's variadic JNI calls made on an app's thread go through the JVM's table, never through `*env`: the class lookup
    of `FindClass` during `JNI_OnLoad`, and the `ATrace_*` functions.
  - apksim makes no variadic and no `va_list` call through the app's table. It still calls plain functions through it
    (`native/jninames.h`, `native/criticalnative.h`), which an app's monitor sees and a device would not show it: those have one
    calling convention.
  - `NativeLoaderTest#forwardedJniTableAvoidsVariadicCalls` counts 100 forwarded A calls (the `@CriticalNative` question),
    where upstream's test counts 305: the fork's `FindClass`, `NewObjectArray` and `ATrace_*` calls never reach the app's table.
- Touches:
  - Upstream files changed:
    - `native/jnifields.h`: `s_get_field_id` asks `IsSameObject` through the pointer kept at install, not through `*env`
    - `native/jniclasses.h`: `s_find_class`, `s_new_object_array` and `jni_classes_install`, which is given the JVM's table; upstream's
      file calls them through `*env`
    - `native/jnibridge.c`, `native/linux/jnibridge_linux.c`: the call of `jni_classes_install`; the Linux one keeps the JVM's table
    - `native/atrace.c`: every call after `atrace_init`
    - `native/expatparser.c`, `native/devicepaths.c`, `native/hwbuffer.c`: the A functions (`CallVoidMethodA`) where upstream has the variadic ones
    - `scripts/native-stubs-check.py`: no variadic call through a thread's table; `native/artbridge.c` is left out of
      it, as every `JNIEnv` there is HotSpot's own and the app is handed the ART engine's stubs
    - `scripts/ci-changes.sh`: `mac-native`, which runs that check, also for `native/linux/`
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
- On upstream sync: a new variadic JNI call in `native/` goes through the saved table (`jni_orig`, `jni`, `jni_classes.jvm`) or becomes the A function;
  `scripts/native-stubs-check.py`, which the proof runs, names the ones that do not. Drop this change when upstream passes the proof without it (the fixture stays).
- Depends on: none.
