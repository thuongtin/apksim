package dev.apksim.replacedfixture;

/** {@link GlActivity} with the OpenGL ES 1 context a GLSurfaceView makes when it is told no version. */
public class Gl1Activity extends GlActivity {
  @Override
  int version() {
    return 1;
  }
}
