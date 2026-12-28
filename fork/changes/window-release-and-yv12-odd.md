# Window release during a post, odd YV12 heights, one line per unknown format

- PR: #161 on thuongtin/apksim
- Why: the last `ANativeWindow_release` on one thread freed the window's buffer while another thread was posting it (a
  segfault); U was looked for in the wrong place in a YV12 buffer of odd height; the line about an unknown window format
  repeated when two alternated, and was printed under the lock every window call takes.
- Behavior to keep:
  - `ANativeWindow_lock` and `unlockAndPost` hold a reference of their own.
  - YV12's U starts chroma stride * height / 2 after V, as AOSP computes it.
  - One line per unknown format, printed with no lock held.
- Touches:
  - Upstream files changed:
    - `native/nativegl.c`
    - `scripts/native-gl-check.py`, `native-loader-check.sh`
    - `testapks/loader-fixture/eglfixture.c`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/EglFixture.kt`, `NativeSurfaceActivity.kt`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeEglTest.kt`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libeglfixture.so`,
      `testapks/composeapp/app/src/main/jniLibs/x86_64/libeglfixture.so`
    - `docs/internals/native.md`, `test-app.md`, `scripts-docs-ci.md`
- Proof: `NativeEglTest` (odd sizes, release during a post, the log line) and `scripts/native-gl-check.py --yv12`.
- On upstream sync: keep the reference and the chroma offset in whatever upstream does with these functions.
- Depends on: window-yv12.md.
