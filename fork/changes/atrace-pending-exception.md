# The app's pending exception over an NDK call answered through Java

- PR: #66, on thuongtin/apksim
- Why: a JNI method that failed may end its trace section or close an asset before it returns, with its exception
  pending. apksim's versions of those functions call Java: they did it with the exception pending and then cleared it, so
  the caller never got it and the call itself did nothing.
- Behavior to keep:
  - `ATrace_*`, `ALooper_forThread`, `ALooper_prepare`, `AAssetManager_open`, `AAssetManager_openDir`,
    `AAsset_openFileDescriptor`, `AndroidBitmap_compress` and `ANativeWindow_*` work with an exception pending, and leave
    the same object pending.
  - `AndroidBitmap_compress` gives it back before it calls the app's write function.
- Touches:
  - Upstream files changed:
    - `native/atrace.c`, `native/alooper.c`, `native/assets.c`, `native/jnigraphics.c`: `hold` and `let_go` around the calls of Java
    - `native/nativegl.c`: its own `hold` and `let_go` moved to the header
    - `testapks/loader-fixture/build.sh`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`
    - `docs/internals/native.md`, `docs/internals/instrumentation-tests.md`
  - New files of the fork:
    - `native/app_exception.h`
    - `testapks/loader-fixture/pendingfixture.c` and its two built libraries
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/PendingFixture.kt`
- Proof:

  ```bash
  scripts/native-loader-check.sh
  ```
- On upstream sync: a new NDK function in `native/` that calls Java holds the exception too; this lists the calls:
  `rg -n 'Call(Static)?\w+MethodA?\(' native`. Drop this change when upstream passes the proof without it (the fixture stays).
- Depends on: #62 (ATrace calls through the JVM's table).
