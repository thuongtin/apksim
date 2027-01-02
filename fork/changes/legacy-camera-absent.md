# A legacy camera that is not there does not open

- PR: #138 on thuongtin/apksim
- Why: `android.hardware.Camera.getNumberOfCameras` said 0 and `Camera.open` still gave a camera, which never has a
  picture. A large app's video recorder showed an empty viewfinder and wrote files without a frame, where a device
  without a camera makes it report an error.
- Behavior to keep:
  - With no such camera, `Camera.open()` is null, and `open(id)` and `getCameraInfo(id)` throw what Android throws.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/camera/ShadowSimLegacyCamera.java`: `checkId` answers with Android's message
      when there is no camera
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/LegacyCameraTest.kt`
- Proof: `LegacyCameraTest`.
- On upstream sync: upstream has a legacy camera since the sync to b5c5db619, and the fork's shadow is gone. Keep only
  the two failures with no camera; drop the entry when upstream's messages match and the test passes without the edit.
  A camera a test registers with `ShadowCamera.addCameraInfo` no longer opens (an app cannot call that from inside the
  device).
- Depends on: none.
