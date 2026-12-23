# An exception from a SurfaceHolder.Callback is logged

- PR: #73, on thuongtin/apksim
- Why: SurfaceView calls its callbacks inside a `try` that logs "Exception configuring surface" and goes on. apksim's
  called them bare, so a messaging app whose surfaceDestroyed throws as its first screen goes ended a few seconds after
  it started.
- Behavior to keep:
  - An `Exception` from surfaceCreated, surfaceChanged or surfaceDestroyed is logged with the tag "SurfaceView" and does
    not reach the caller. An `Error` does.
  - It ends that round: the callbacks after the one that threw are not told, then or later. A new size is told to all.
  - The surface of a view that leaves its window is released all the same.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/video/ShadowSimSurfaceView.java`: `tell`, `onDetachedFromWindow`
    - `testapks/replaced-class-fixture/src/dev/apksim/replacedfixture/SurfaceActivity.java` and the APK
    - `scripts/replaced-class-check.sh`
    - `docs/internals/media.md`
- Proof: `scripts/replaced-class-check.sh`, the SurfaceView lines "one throws in surfaceCreated" to "its surface is
  released"
- On upstream sync: drop it when upstream catches these itself and the check passes without this change's code.
- Depends on: none.
