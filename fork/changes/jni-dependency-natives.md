# JNI_OnLoad is looked up in the libraries a library needs too

- PR: #39, on thuongtin/apksim
- Why: ART finds `JNI_OnLoad` with `dlsym` in the library the app loads, and `dlsym` searches the libraries that one needs.
  apksim looked in the loaded library alone, so a messaging app whose WebRTC `JNI_OnLoad` is in a dependency it never
  loads itself aborted at the first call. (Its `Java_*` functions, once part of this change, came with upstream's 1192.)
- Behavior to keep:
  - `JNI_OnLoad` of a library without one is that of the first library it needs that has one, breadth first.
  - It runs once for each library the app loads, so again when the app loads that dependency itself.
- Touches:
  - Upstream files changed:
    - `native/jnibridge.c`, `native/linux/jnibridge_linux.c`: `nativeOnLoad`
    - `testapks/loader-fixture/depjavafixture.c`, `onloadfixture.c` (and the libraries built from them),
      `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DepJavaFixture.kt`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: upstream's test wanted
      the dependency's `JNI_OnLoad` not to run, which is not what ART does
    - `docs/internals/native.md`
- Proof: after `scripts/build-native.sh` and building the test app and its androidTest APK:

  ```bash
  scripts/native-loader-check.sh
  ```
- On upstream sync: drop this change when upstream passes the proof without it (the test stays, and upstream's
  `childOnLoadRan` assertion does not come back).
- Depends on: none.
