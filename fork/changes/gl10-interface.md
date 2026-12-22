# A GLSurfaceView renderer gets a GL10

- PR: #29, on thuongtin/apksim
- Why: `EGLContext.getGL()`, which a GLSurfaceView hands its renderer as the `GL10` argument, was null, so an app that
  asked it for the GPU's name ended with a NullPointerException. `GLES20.glGetString` was null too with the stand-in GL.
- Behavior to keep:
  - The argument is never null and has every GL10 and GL11 interface a device's has.
  - Its calls that OpenGL ES 2 has too reach the current context; ES 1's own are accepted and draw nothing.
  - A call only an ES 1 context takes (`glEnable(GL_TEXTURE_2D)`) reaches one, and leaves no error in an ES 2 context.
  - `glGetString` with a current context is not null for the names ES 2 has, in Java and in native code.
  - A shader's and a program's log and a shader's source are never null.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/com/google/android/gles_jni/EGLContextImpl.java`: `getGL`
    - `runtime/src/main/java/com/google/android/gles_jni/EGLImpl.java`: its comment
    - `runtime/src/main/java/dev/apksim/gl/Gl.java`: `stubString`, and the version `current` remembers for it
    - `runtime/src/main/java/dev/apksim/gl/ShadowSimGLES20.java`: generated again
    - `scripts/gen-gles-shadows.py`: the strings' answers without a real GL
    - `native/jnigraphics.c`: `gl_get_string`, the same strings
    - `testapks/replaced-class-fixture/src/dev/apksim/replacedfixture/GlActivity.java`: the renderer uses it
    - `testapks/replaced-class-fixture/AndroidManifest.xml`: `Gl1Activity`
    - `testapks/replaced-class-fixture/replaced-class-fixture.apk`: rebuilt from it
    - `scripts/replaced-class-check.sh`: what the renderer must say
    - `docs/internals/rendering.md`: the EGL10 and GLSurfaceView entries
    - `website/pages/limitations.md`: what the stand-in GL's strings are
  - New files of the fork:
    - `runtime/src/main/java/com/google/android/gles_jni/GL10Calls.java`: the interface
    - `testapks/replaced-class-fixture/src/dev/apksim/replacedfixture/Gl1Activity.java`: a renderer with an ES 1 context
- Proof: `scripts/replaced-class-check.sh`, after `scripts/build.sh`: its GLSurfaceView cases,
  with and without `--gles on`.
- On upstream sync: drop this change when upstream passes the proof without it.
