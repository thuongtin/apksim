# @CriticalNative methods get their arguments alone

- PR: #PRF, on thuongtin/apksim
- Why: ART calls a `@CriticalNative` method's code without `JNIEnv*` and the class. The JVM passes both, so a large video
  app's native code took the class for its first argument, a pointer, wrote over its header, and the next garbage collection
  crashed.
- Behavior to keep:
  - A static native method of primitive types annotated `@CriticalNative` is called with its arguments alone, whether it was
    found by name or registered. Every other native method is called as before.
  - Registering a class's natives does not run its static initializer.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/ClassTranslator.java`: `isCritical` marks the method with `ACC_STRICT`
    - `runtime/src/main/java/dev/apksim/ElfLoader.java`: `link`
    - `native/jnibridge.c`: the Mac's stubs drop the first two arguments
    - `native/linux/jnibridge_linux.c`: stubs of its own, and RegisterNatives in the table
    - `docs/internals/native.md`, `docs/internals/translator-and-caches.md`: how it works
    - `testapks/loader-fixture/build.sh`: builds the new fixture
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: the test
  - New files of the fork:
    - `native/critical.h`: which methods of a RegisterNatives are marked, for both bridges
    - `testapks/loader-fixture/criticalfixture.c`: the native code of the test
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/CriticalFixture.kt`: its Java side
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libcriticalfixture.so`: the fixture, built
    - `testapks/composeapp/app/src/main/jniLibs/x86_64/libcriticalfixture.so`: the fixture, built
- Proof: `NativeLoaderTest.criticalNativesGetTheirArgumentsAlone` in the test app, after `scripts/build.sh` and
  `scripts/build-native.sh`:

  ```bash
  python3 scripts/instrument.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk \
    testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.NativeLoaderTest
  ```
- On upstream sync: when upstream calls these methods as ART does, keep upstream's if the proof still passes, and drop the
  mark in the translator with `critical.h`.
