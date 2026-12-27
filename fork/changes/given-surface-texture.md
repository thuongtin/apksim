# A TextureView shows the SurfaceTexture an app gives it

- PR: none yet, on thuongtin/apksim
- Why: only the SurfaceTexture a TextureView makes itself was registered as the view's. With one the app made or kept
  (`setSurfaceTexture`) the view stayed empty, whatever drew into it.
- Behavior to keep:
  - The view shows the last frame the texture has when it is given, and each one after it.
  - A texture the listener keeps (`onSurfaceTextureDestroyed` false) carries its last picture to the next view.
  - The texture's own listener hears of each frame, so a subclass that listens beside the view does too.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/video/ShadowSimTextureView.java`, `ShadowSimSurfaceTexture.java`, `VideoSurfaces.java`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/SurfaceCanvasTest.kt`
    - `docs/internals/rendering.md`
- Proof: `SurfaceCanvasTest` (`aViewShowsWhatATextureOfTheAppsAlreadyHas`, `aTextureMovesToAnotherViewWithItsPicture`,
  `aTextureOfTheAppsStillTellsTheAppOfItsFrames`).
- On upstream sync: upstream may do this itself: rendering.md listed it as not done.
- Depends on: none.
