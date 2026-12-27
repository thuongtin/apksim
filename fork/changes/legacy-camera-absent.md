# A legacy camera that is not there does not open

- PR: none yet, on thuongtin/apksim
- Why: `android.hardware.Camera.getNumberOfCameras` said 0 and `Camera.open` still gave a camera, which never has a
  picture. A large app's video recorder showed an empty viewfinder and wrote files without a frame, where a device
  without a camera makes it report an error.
- Behavior to keep:
  - With no such camera, `Camera.open()` is null, and `open(id)` and `getCameraInfo(id)` throw what Android throws.
  - A camera a test registers with `ShadowCamera.addCameraInfo` opens as before.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: one row in `BASE_SHADOWS`
    - `docs/stub-census.tsv`
    - `docs/internals/media.md`
    - `website/pages/limitations.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/camera/ShadowSimLegacyCamera.java`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/LegacyCameraTest.kt`
- Proof: `LegacyCameraTest`.
- On upstream sync: drop it when upstream has a legacy camera or answers its absence, and the test passes without this.
- Depends on: none.
