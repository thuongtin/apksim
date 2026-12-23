# Native methods with any number of arguments

- PR: #68, on thuongtin/apksim
- Why: on a Mac the JVM packs a native method's stack arguments, and an app's code expects each in 8 bytes. apksim put
  right up to 48 of them and handed a method with more on as it was. A large social app's HTTP client has a native
  `init` of 75 arguments, took a packed pair of ints for an object and died of SIGSEGV in `NewGlobalRef` (exit 134).
- Behavior to keep:
  - Every stack argument of a native method is adapted, up to the 255 a method can have.
- Touches:
  - Upstream files changed:
    - `native/jnibridge.c`: `Layout`, `jt_fill`, `native_entry`
    - `testapks/loader-fixture/loaderfixture.c` and its built libraries
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/LoaderFixture.kt`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`
    - `docs/internals/native.md`
- Proof: `NativeLoaderTest.nativeEntryTakesAsManyArgumentsAsTheMethodHas`, run by `scripts/native-loader-check.sh` on a
  Mac. On Linux the test passes without this change, so a pass there says nothing about it.
- Not done: a `@CriticalNative` method on Linux takes up to 24 words of stack arguments (`MAX_STACK` in
  `native/linux/jnibridge_linux.c`).
- On upstream sync: drop it when upstream passes the test on a Mac without this change's code.
- Depends on: none.
