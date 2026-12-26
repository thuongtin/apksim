# Record high AAC requests at the encoder rate, fail empty tracks and apply AVC rate changes

- PR: #132
- Why: a silent track or a movie with a missing track looked successful. The Mac encoder accepted a new average rate without using it.
- Behavior to keep:
  - Requests for 64, 88.2 and 96 kHz capture at 48 kHz, with the same pitch and duration. Switching inputs late
    in a pause leaves out only the rest of the pause from the new input.
  - An empty requested track fails MediaRecorder.stop after the movie box is written. Audio needs one AAC
    block at the effective rate on either the device clock or the monotonic clock, excluding pauses. This
    keeps Thread.sleep working in tests. Release still closes the listener. MediaMuxer is unchanged.
  - Preserve presentation times across pauses using the same clock before and after each pause. Mixed
    timestamps share an active timeline; video and audio end together.
  - A live AVC change down and up takes effect without dropping pictures or moving their timestamps.
    Ignore changes within one kbit/s bucket. Send SPS/PPS on every key frame differing from the initial
    format, and once when returning to the original level.
    Distinct VBR changes still cost a new session and a key frame each (see docs/internals/media.md).
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/video/ShadowSimMediaRecorder.java`: prepare, picture timestamps and finish
    - `runtime/src/main/java/dev/apksim/video/SimEncoder.java`, `native/h264enc.m`: AVC session replacement
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/MediaCaptureTest.kt`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/MediaCodecsTest.kt`
    - `testapks/gaps-fixture/src/dev/apksim/gapsfixture/Main.java`: let the silent recording run before stop
    - `testapks/gaps-fixture/gaps-fixture.apk`, `testapks/gaps-fixture/gaps-fixture-quiet.apk`
    - `scripts/ci-tests.sh`, `docs/internals/media.md`, `website/docs/devices-and-launch-options.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/video/RecorderSound.java`: share the AAC block size
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/MediaRecorderSoundTest.kt`
- Proof: run `MediaRecorderSoundTest` in the mic leg of `scripts/ci-tests.sh`, then `MediaCaptureTest`,
  `MediaFilesTest` and `MediaCodecsTest` without a microphone. Use both clocks (default and `--realtime-clock`).
  Run `python3 scripts/known-gaps-check.py` with the rebuilt fixtures.
- On upstream sync: keep the recorder checks out of Mp4Writer. Drop session replacement only if the in-place
  change passes both rate steps and retains all timestamps.
- Depends on: `mediarecorder-microphone-sound.md`
