# Native threads that called the NDK leave no Java thread

- PR: #161 on thuongtin/apksim
- Why: `hwbuffer.c`, `nativegl.c`, `assets.c`, `alooper.c` and `atrace.c` attached a thread of an app's library and
  detached it with a pthread key's destructor, which on macOS is too late. Each such thread left a Java thread for good,
  which adds up in an app that plays video for long.
- Behavior to keep:
  - A native thread that ends after calling the NDK leaves no Java thread.
  - A thread Java made or somebody else attached is not detached for it.
- Touches:
  - Upstream files changed:
    - `native/alooper.c`, `assets.c`, `atrace.c`, `hwbuffer.c`, `nativegl.c`
    - `scripts/ci-changes.sh`, `native-loader-check.sh`
    - `testapks/loader-fixture/build.sh`
    - `docs/internals/native.md`
  - New files of the fork:
    - `testapks/loader-fixture/ndkthreadfixture.c`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/NdkThreadFixture.kt`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NdkThreadsTest.kt`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libndkthreadfixture.so`,
      `testapks/composeapp/app/src/main/jniLibs/x86_64/libndkthreadfixture.so`
  - `native/javathread.h` (a file of the fork): a thread is registered for its detach once.
- Proof: `NdkThreadsTest`.
- On upstream sync: a new attach in upstream's native code goes through `java_env` too.
- Depends on: opensl-es.md (`javathread.h`).
