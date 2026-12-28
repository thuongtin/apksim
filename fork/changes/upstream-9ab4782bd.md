# Bring in upstream through 9ab4782bd with its cached errno and app environment, keeping the fork's native additions

- PR: #158, on thuongtin/apksim
- Why: upstream's 7 commits wrap every libc function behind an errno trampoline, send shims' JNI calls as arrays and
  give the app an environment of its own, in the native files where the fork has its own work.
- Behavior to keep:
  - `bionic_lookup` still answers the fork's `opensles_lookup` and `sensors_lookup`, before the trampoline: those are not
    libc. The fork's other lookups (`icu`, the DBT) stay behind it.
  - A shim that asks who called it (`__builtin_return_address`) asks through `behind_esync`, as `s_mmap` does before the
    fork's DBT step, or is in `esync_skip_names`, as `android_dlopen_ext` is.
  - apksim's variadic calls go through the JVM's table and the new `jvalue` array forms keep it: `atrace`'s `jni->`,
    `jni_classes.jvm`, and `jni_fields.is_same_object` in upstream's new `jnifields.h`: a function pointer, not the table's
    address, as Linux frees that table once it is installed. `jnistrings.h` and `jnifields.h` are both
    installed, in the Mac's `jnibridge.c` and in Linux's.
  - An app's `Os.environ` and native `getenv` do not name the Mac's account or home (app-environment).
  - `NativeLoaderTest#forwardedJniTableAvoidsVariadicCalls` expects the fork's 100 calls, not 305 (hooked-jni-table).
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `s_mmap`, `bionic_lookup`, `esync_skip_names`
    - `native/bionic_common.c`: both sides' includes
    - `native/atrace.c`, `native/jniclasses.h`, `native/jnifields.h`, `native/jnibridge.c`, `native/linux/jnibridge_linux.c`
    - `native/criticalnative.h`, `native/hwbuffer.c`: upstream's A calls, which say what the fork's said
    - `scripts/critical-thunk-check.c`: upstream's file; its `e_call` takes the `jvalue` array, so the fork's wrapper is gone
    - `native/native_census.h`: generated again; `scripts/native-census.tsv`: both sides' rows
    - `runtime/src/main/java/dev/apksim/dex/ArtAccess.java`: `ClassLoader.parent` beside `FileDescriptor.descriptor`
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`, `OsEnv.java`, `AppProperties.java`
    - `testapks/loader-fixture/build.sh`, both `libloaderfixture.so` built from the merged sources, `scripts/ci-changes.sh`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`, `OsEnvTest.kt`
    - `docs/internals/native.md`, `scripts-docs-ci.md`
  - New files of the fork: none
- Proof:
  `python3 scripts/run-quick-checks.py -j 4`, `scripts/native-loader-check.sh`, `scripts/check-translator.sh`,
  `experimental/dbt/build.sh`, `scripts/check-mac-handoff.py`, `scripts/instance-import-check.py`, and on Linux
  `scripts/critical-thunk-check.sh`.
- On upstream sync: a new shim that reads its return address goes through `behind_esync` or the skip list; a new JNI call
  in the files above uses the saved table. `native_census.h` is generated, and the built libraries are built again from the
  merged sources.
- Depends on: hooked-jni-table, app-environment, native-sensors, opensl-es, android-dlopen-ext, same-isa-translator.
