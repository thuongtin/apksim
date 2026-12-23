# GLUtils makes a texture of a Bitmap

- PR: #76, on thuongtin/apksim
- Why: `GLUtils.texImage2D` and `texSubImage2D` were unimplemented natives that answered success, so the texture stayed
  empty. A large chat app started with `--gles on` drew its first pages' pictures black.
- Behavior to keep:
  - A Bitmap's pixels are uploaded premultiplied and R first, whatever Skia's own order is.
  - The formats, types and refusals ("invalid Bitmap format") are those of AOSP's `util.cpp`.
  - With the stand-in GL a Bitmap is checked and nothing is uploaded.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/NativeBitmaps.java`: `format` and its constants are public
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: a row in `BASE_SHADOWS`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/GlesTest.kt`
    - `docs/stub-census.tsv`
    - `docs/internals/rendering.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/gl/ShadowSimGLUtils.java`
- Proof: `GlesTest#aBitmapIsATexture`
- On upstream sync: drop it when upstream implements GLUtils' natives and the test passes without this change's code.
- Depends on: none.
