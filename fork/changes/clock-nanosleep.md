# clock_nanosleep and renameat2 for native code

- PR: #75, on thuongtin/apksim
- Why: the Mac's shim answered both system calls and had neither C library name. The stub said ENOSYS at once, where Rust's
  `thread::sleep` panics on anything but 0 and EINTR. The native libraries of two large chat apps sleep that way.
- Behavior to keep:
  - `clock_nanosleep` sleeps for a time or until one, gives the error as its result and leaves errno alone.
  - `renameat2` renames, and refuses any flag with EINVAL.
- Not done: `renameat2`'s flags. An interrupted sleep has no test.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `s_clock_nanosleep`, `s_renameat2`
    - `scripts/native-census.tsv`
    - `testapks/loader-fixture/libcfixture.c`, and built from it
      `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so`,
      `testapks/composeapp/app/src/main/jniLibs/x86_64/libloaderfixture.so`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`
    - `docs/internals/native.md`
  - New files of the fork: none
- Proof:

  ```bash
  scripts/native-loader-check.sh
  ```
- On upstream sync: rebuild `libloaderfixture.so` rather than choosing one side's. Drop this change when upstream passes the proof without it.
- Depends on: none.
