# MediaCodec's H.264 encoder gives key frames only when asked, with many sessions at once

- PR: #156, on thuongtin/apksim
- Why: non-real-time VideoToolbox sessions that encode at the same time put in key frames of their own, which broke the
  app's key frame interval and the tests that count key frames or bytes.
- Behavior to keep:
  - `nativeOpenYuv`'s session is `RealTime`, not the low-latency encoder
  - 16 sessions at once give key frames only when asked and encode every picture
- Touches:
  - Upstream files changed:
    - `native/h264enc.m`: `nativeOpenYuv`, a comment in `nativeSetBitrate`
    - `scripts/run-quick-checks.py`
    - `docs/internals/media.md`, `docs/internals/scripts-docs-ci.md`
  - New files of the fork:
    - `scripts/check-h264-keyframes.sh`, `scripts/H264KeyframesCheck.java`
- Proof: `scripts/check-h264-keyframes.sh`
- On upstream sync: if upstream opens the session another way, run the proof on a Mac before taking it.
