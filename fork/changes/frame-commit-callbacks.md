# registerFrameCommitCallback is answered

- PR: #45, on thuongtin/apksim. The code is upstream's open pull request
  [1152](https://github.com/aglose/apksim/pull/1152), its authors kept.
- Why: `ViewRootImpl` has no surface of its own here, so it never ran the callbacks given to
  `ViewTreeObserver.registerFrameCommitCallback`. An app that waits for one before it goes on waited for good.
- Behavior to keep:
  - In a running app each callback of a hardware-accelerated window runs once, on the main thread, after the frame its
    window recorded was drawn; one registered in a callback or in `onDraw` belongs to the next frame.
  - A callback waiting makes the frame be drawn also where drawing is put off (`deferRaster`), a screenshot does not
    lose it, nor does a dialog that closed after it recorded.
  - A test run (`--instrument`) does not deliver them.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/HwRenderer.java`: `captureCommits`, `takeCommits`, the third argument of `draw`, and
      the raster thread before `SimWindow.present`
    - `runtime/src/main/java/dev/apksim/Host.java`: `flushRaster`, `dispatchOnDraw`, the frame's draw
    - `scripts/frame-order-check.sh`: `Commit`, `Late`, `OnDraw`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/FrameOrderActivity.kt`
    - `docs/internals/rendering.md`, `docs/internals/scripts-docs-ci.md`, `website/pages/limitations.md`
- Proof: after `scripts/build.sh`, with the test app running under `--control 7400`:

  ```bash
  scripts/frame-order-check.sh 7400
  ```
- On upstream sync: drop this when upstream merges #1152, and take its version of every file above. In `HwRenderer` keep the
  fork's `SimWindow.present(buffer, width, height)` (device-pixels-and-named-slot.md) beside it.
- Depends on: `device-pixels-and-named-slot.md` for the call beside it.
