# A native window takes YV12 frames

- PR: #153 on thuongtin/apksim
- Why: `ANativeWindow_setBuffersGeometry` ignored YV12 and answered 0, so the window stayed RGBA_8888. A video player
  that decodes in software asks for YV12 on every frame, and its video was black.
- Behavior to keep:
  - The window takes YV12: `getFormat` answers it and `lock` gives Android's layout (Y, V, U; strides rounded up to 16).
  - A SurfaceView given YV12 by `holder.setFormat` has a YV12 window.
  - `unlockAndPost` shows the frame converted as BT.601, limited range.
- Touches:
  - Upstream files changed:
    - `native/nativegl.c`
    - `runtime/src/main/java/dev/apksim/NativeWindows.java`
    - `scripts/native-gl-check.py`
    - `testapks/loader-fixture/eglfixture.c`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/EglFixture.kt`, `NativeSurfaceActivity.kt`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeEglTest.kt`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libeglfixture.so`
    - `testapks/composeapp/app/src/main/jniLibs/x86_64/libeglfixture.so`
    - `docs/internals/native.md`, `test-app.md`, `scripts-docs-ci.md`
- Proof: `NativeEglTest` (`yv12FramesReachTheTextureView`, `yv12FramesReachATextureViewThroughTheAppsOwnTexture`) and
  `scripts/native-gl-check.py`.
- On upstream sync: upstream may add YV12 itself; keep one conversion and both tests.
- Depends on: none.
