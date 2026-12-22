# The decoder factory's constructor with two factories

- PR: #NN, on thuongtin/apksim
- Why: apksim gives an app a subclass of libwebrtc's `DefaultVideoDecoderFactory`, and it lacked the constructor that one
  build of libwebrtc has: a large messaging app stopped a few seconds after its start with NoSuchMethodError.
- Behavior to keep:
  - `new DefaultVideoDecoderFactory(hardware, platformSoftware)` works, and H.264 is still added to what it lists.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/video/SimVideoDecoderFactory.java`,
      `runtime/stubs/org/webrtc/DefaultVideoDecoderFactory.java`: the constructor
    - `docs/internals/media.md`
  - New files of the fork:
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DecoderFactoryTest.kt`
    - `testapks/composeapp/app/src/androidTest/java/org/webrtc/DefaultVideoDecoderFactory.java`, `EglBase.java`,
      `VideoCodecInfo.java`, `VideoDecoder.java`, `VideoDecoderFactory.java` beside it
- Proof:
  ```bash
  python3 scripts/instrument.py APP.apk TEST.apk -e class dev.apksim.composeapp.DecoderFactoryTest
  ```
- On upstream sync: drop it when upstream's `SimVideoDecoderFactory` has the constructor (the test stays).
- Depends on: none.
