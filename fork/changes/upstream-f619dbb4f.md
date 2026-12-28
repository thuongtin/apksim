# Bring in upstream through f619dbb4f without losing the fork's binary translator, argument limit and isolation

- PR: #154 on thuongtin/apksim
- Why: upstream's 20 commits add W^X refusals, `@CriticalNative`, an incremental native build and a shared-JVM desktop
  where the fork had changed the same code.
- Behavior to keep:
  - The `mprotect` that upstream refuses is not refused for a translated library's guest pages, which are never executed
    directly (`dbt_is_guest` in `bionic.c`), and no W^X note is written for them.
  - A raw system call from translated code names the guest instruction after its `svc` in the crash report
    (`raw_caller_pc` in `rawsyscalls.c`): there is no thunk branch to follow there.
  - A `@CriticalNative` method of a translated library is called at its `DBT_ENTRY`, and takes as many arguments as an
    ordinary one (55 in the fixture, on both platforms).
  - No variadic call goes through the app's `JNIEnv` table (hooked-jni-table): `criticalnative.h` asks the loader with
    `CallStaticObjectMethodA`.
  - The shared-JVM desktop stays opt-in (`apksim os --shared-jvm`): an ordinary launch keeps its own process, sandbox,
    proxy and device identity.
  - `repro.sh` still redacts `--env` values beside upstream's `--header` and `--header-file`.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`, `native/rawsyscalls.c`: the guest pages
    - `native/jnibridge.c`, `native/linux/jnibridge_linux.c`, `native/elfloader.h`: both sides' argument layouts
    - `native/criticalnative.h`: the non-variadic call
    - `scripts/build-native.sh`, `scripts/build-native-check.py`: the fork's sources and targets in upstream's builder;
      the header case leaves alone a unit that does not include `elfloader.h` in the fork
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: 55 arguments are called
    - `testapks/loader-fixture/criticalfixture.c`: the comment that says so
    - `scripts/critical-thunk-check.c`: its stand-in `JNIEnv` has `CallStaticObjectMethodA`
  - New files of the fork: none
- Proof:
  `python3 scripts/run-quick-checks.py -j 4`, `scripts/check-translator.sh`, `scripts/native-loader-check.sh`,
  `python3 scripts/native-stubs-check.py`, `python3 scripts/build-native-check.py`,
  `python3 scripts/instance-import-check.py`, `scripts/app-processes-check.sh`, and on Linux
  `scripts/critical-thunk-check.sh`.
- On upstream sync: keep the `dbt_is_guest` checks wherever upstream adds a rule about what code may run or who called.
  A new variadic JNI call of upstream's becomes the `A` function.
- Depends on: hooked-jni-table, jni-many-stack-arguments.
