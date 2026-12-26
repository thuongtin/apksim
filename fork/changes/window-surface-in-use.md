# The window draws no frame into a surface the screen still reads

- PR: #116, on thuongtin/apksim
- Why: the window's three IOSurfaces were taken in turn, whether or not the window server or the layer still had the next one.
  About one frame in 150 was copied into a surface in use, which can show parts of two frames, and a busy Cocoa main
  thread was left one commit for every frame it had missed.
- Behavior to keep:
  - No frame is copied into the layer's surface, and none into one in use (`IOSurfaceIsInUse`) while another is free or a fourth can be made.
  - At most one frame waits for the main thread; it is the newest, and the ones it replaced still count in `commits`.
  - Choosing a surface, copying into it and handing it over is one step (`presentLock`): two threads can present at once.
  - `nativeResize` shows the frame that waits before the old size's surfaces go.
- Touches:
  - Upstream files changed:
    - `native/simwindow.m`: `nativePresent`, `nativeOpen`, `nativeResize`, `nativeRecordStart`, `nativeRecordStop`
    - `docs/internals/rendering.md`, `scripts-docs-ci.md`
    - `.github/workflows/ci.yml`: a step in `mac-native`
  - New files of the fork:
    - `scripts/window-surfaces-check.sh`
- Proof: `scripts/window-surfaces-check.sh`, on a Mac and in `mac-native`.
- On upstream sync: keep `writeSurface` and `showPending` as the only code that picks and shows a surface. May be dropped when
  upstream checks `IOSurfaceIsInUse` before it reuses one.
- Depends on: device-pixels-and-named-slot.
