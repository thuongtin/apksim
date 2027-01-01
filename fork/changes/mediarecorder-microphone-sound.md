# MediaRecorder records the simulated microphone

- PR: #129, on thuongtin/apksim
- Why: every recording with sound was silent (max -91 dB), with `--mic` too: the recorder wrote silent AAC packets at stop.
- Behavior to keep:
  - With `--mic`, the AAC track holds what the simulated microphone hears, read through `Microphone.Capture`, as many
    samples as the recorder's clock says are due; what a pause covers is left out. The host's microphone is never opened.
  - The encoder's priming is in the track's edit list, so sound and pictures line up in a player.
  - `setAudioSource` refuses a source out of range, and with a microphone also a missing RECORD_AUDIO, REMOTE_SUBMIX and
    the FM tuner. `getMaxAmplitude` follows the input.
  - Without `--mic` the track is silence, and `KnownGaps` says so.
  - A recorder ends with its app, the `RECORD_AUDIO` check is the app's own, and `micwatch` can feed the input
    (upstream's, grafted onto the fork's clock-paced reading in the sync to b5c5db619; its `MicTrack` is not used).
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/video/ShadowSimMediaRecorder.java`
    - `runtime/src/main/java/dev/apksim/video/Mp4Writer.java`: `Track.delay`, the edit list
    - `runtime/src/main/java/dev/apksim/video/SimAudio.java`, `native/audio.m`, `native/linux/avaudio_linux.c`: `nativeEncoderDelay`
    - `runtime/src/main/java/dev/apksim/Microphone.java`: `permitted`, `Capture.take` and `pass`
    - `runtime/src/main/java/dev/apksim/KnownGaps.java`, `ShadowKnownGaps.java`
    - `scripts/ci-tests.sh`, `scripts/subsystem-audit.py`
    - `docs/internals/media.md`, `robolectric-overrides.md`, `website/pages/limitations.md`,
      `website/docs/devices-and-launch-options.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/video/RecorderSound.java`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/MediaRecorderSoundTest.kt`
- Proof: `MediaRecorderSoundTest` with `--mic synthetic` (`scripts/ci-tests.sh`): 4 of its first 5 tests failed before the change.
- On upstream sync: if upstream feeds MediaRecorder from the microphone itself, keep the clock-paced reading and the
  edit list unless its recordings pass `MediaRecorderSoundTest`.
