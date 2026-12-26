# Record high AAC requests at the encoder rate, fail empty tracks and apply AVC rate changes

- PR: #132
- Why: a silent track or a movie with a missing track looked successful. The Mac encoder accepted a new average rate without using it.
- Behavior to keep:
  - Requests for 64, 88.2 and 96 kHz capture at 48 kHz, with the same pitch and duration. Switching inputs late
    in a pause leaves out only the rest of the pause from the new input.
  - An empty requested track fails MediaRecorder.stop. Release still closes the listener. MediaMuxer is unchanged.
  - A live AVC change down and up takes effect without dropping pictures or moving their timestamps.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/video/ShadowSimMediaRecorder.java`: prepare and finish
    - `runtime/src/main/java/dev/apksim/video/SimEncoder.java`, `native/h264enc.m`: AVC session replacement
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/MediaCaptureTest.kt`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/MediaCodecsTest.kt`
    - `scripts/ci-tests.sh`, `docs/internals/media.md`, `website/docs/devices-and-launch-options.md`
  - New files of the fork:
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/MediaRecorderSoundTest.kt`
- Proof: run `MediaRecorderSoundTest` in the mic leg of `scripts/ci-tests.sh`, then `MediaCaptureTest`,
  `MediaFilesTest` and `MediaCodecsTest#anH264EncoderKeepsToItsBitRate` without a microphone.
- On upstream sync: keep the recorder checks out of Mp4Writer. Drop session replacement only if the in-place
  change passes both rate steps and retains all timestamps.
- Depends on: `mediarecorder-microphone-sound.md`
