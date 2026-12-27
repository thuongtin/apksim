# alarm in a process native code forked

- PR: none yet, on thuongtin/apksim
- Why: `alarm` was refused everywhere. A large video app's crash reporter forks a child to write its report and gives it 30 or 120 seconds; without
  the alarm a child that hangs stays.
- Behavior to keep:
  - In a forked process `alarm` is the host's: SIGALRM ends that process, `alarm(0)` takes it back.
  - In the app's own process, or with a handler installed for SIGALRM, it is logged as unsupported and nothing is set: handlers do not run, and the
    signal would end the process.
- Touches:
  - Upstream files changed:
    - `native/bionic_signals.c`: `s_alarm`
    - `scripts/native-census.tsv`, `docs/internals/native.md`
    - `testapks/loader-fixture/libcfixture.c`, `missingfixture.c`,
      `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so` and
      `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libmissingfixture.so` built from them, `NativeLoaderTest.kt`
  - New files of the fork: none
- Proof: `NativeLoaderTest#aForkedProcessEndsAtItsAlarm`.
- On upstream sync: rebuild both libraries rather than choosing one side's.
- Depends on: none.
