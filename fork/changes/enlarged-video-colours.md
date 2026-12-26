# A video enlarged a little keeps its colours

- PR: none yet, on thuongtin/apksim
- Why: a video shown 2 to 22 % larger than its own size was much too dark: red 254 became 75. VideoToolbox's pixel transfer does
  that on macOS 27 when it writes into plain memory.
- Behavior to keep:
  - `nativePictureToRgba` transfers into an IOSurface-backed buffer and copies the rows out, also for a BGRA Bitmap.
  - A buffer is kept for each of the last two sizes, under `transferLock`.
- Touches:
  - Upstream files changed:
    - `native/videotoolbox.m`: `nativePictureToRgba`, `transferredOf`
    - `runtime/src/main/java/dev/apksim/video/SelfTest.java`: `enlarged`
    - `docs/internals/media.md`
- Proof: `selftest work/media/clip.h264` on a Mac says `enlarged: red at 16 of 16 sizes ok`; before the change it was 5 of 16.
- On upstream sync: drop it when upstream's own transfer passes that check.
- Depends on: none.
