# JNI strings outside the BMP are UTF-8

- PR: #138 on thuongtin/apksim
- Why: HotSpot's `GetStringUTFChars` writes an emoji as two surrogates of 3 bytes each, ART's as one 4-byte UTF-8 sequence,
  which is what an app's native code passes on. An emoji in a caption came out of a large app's video editor as six U+FFFD.
- Behavior to keep:
  - `GetStringUTFChars`, `GetStringUTFLength` and `GetStringUTFRegion` write 4 bytes for a surrogate pair, and
    `NewStringUTF` and `ThrowNew` read them. NUL and half a pair are as before.
  - Not done: `FindClass` and the member lookups still read a name in HotSpot's form only.
  - The JDK's own libraries still get HotSpot's form.
- Touches:
  - Upstream files changed:
    - `native/jnibridge.c`, `native/linux/jnibridge_linux.c`: the include and one call in `install_table`
    - `native/jnibind.h`: `nativeBind` reads the method's name and signature through `jni_orig`, for HotSpot's
      `RegisterNatives` (upstream moved this code out of both bridges)
    - `testapks/loader-fixture/build.sh`, `scripts/ci-changes.sh` (the loader job for the fixture)
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: one test
    - `docs/internals/native.md`, `docs/internals/instrumentation-tests.md`
  - New files of the fork:
    - `native/jnistrings.h`
    - `testapks/loader-fixture/stringfixture.c` and its two built libraries
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/StringFixture.kt`
- Proof: `NativeLoaderTest.jniStringsAreUtf8OutsideTheBmp`.
- On upstream sync: drop it when upstream's table answers these as ART and the test passes without this.
- Depends on: none.
