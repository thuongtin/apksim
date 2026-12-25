package dev.apksim.replacedfixture;

import android.app.Activity;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;
import javax.microedition.khronos.opengles.GL11;
import javax.microedition.khronos.opengles.GL11ExtensionPack;

/**
 * A GLSurfaceView that draws all the time, is paused and resumed as an activity does, and then removed. It draws through
 * the GL10 its renderer is handed, as libGDX reads its version (`EGLContext.getGL()`).
 */
public class GlActivity extends Activity implements GLSurfaceView.Renderer {
  private GLSurfaceView view;
  private boolean resumedOnce;
  private int frames;
  private long first;
  private String version;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    view = new GLSurfaceView(this);
    if (version() != 1) view.setEGLContextClientVersion(version());
    view.setRenderer(this);
    setContentView(view);
    Say.line("GLSurfaceView made");
  }

  /** The OpenGL ES version asked for: 1 is what a GLSurfaceView asks for when it is told none. */
  int version() {
    return 2;
  }

  @Override
  public void onSurfaceCreated(GL10 gl, EGLConfig config) {
    Say.line("onSurfaceCreated on " + (Thread.currentThread() == getMainLooper().getThread() ? "the main thread" : "a GL thread"));
    version = String.valueOf(GLES20.glGetString(GLES20.GL_VERSION));
    android.util.Log.i("replacedversion", version);
    Say.line("its GL10 has GLES20's version " + version.equals(String.valueOf(gl.glGetString(GL10.GL_VERSION))));
    // An OpenGL ES 1 renderer's calls, on the argument it is given (null once, which ended the app).
    gl.glEnable(GL10.GL_TEXTURE_2D);
    gl.glMatrixMode(GL10.GL_PROJECTION);
    gl.glLoadIdentity();
    android.opengl.GLU.gluPerspective(gl, 45f, 1f, 0.1f, 100f);
    gl.glDrawArrays(GL10.GL_TRIANGLES, 0, 3);
    Say.line("its GL10 has GL11 " + (gl instanceof GL11 && gl instanceof GL11ExtensionPack)
        + ", the same version " + java.util.Objects.equals(version, gl.glGetString(GL10.GL_VERSION))
        + ", no error " + (gl.glGetError() == GL10.GL_NO_ERROR));
    android.util.Log.i("replacedtexture", String.valueOf(((GL11) gl).glIsEnabled(GL10.GL_TEXTURE_2D)));
    boolean named = true;
    for (int name : new int[] {GLES20.GL_VENDOR, GLES20.GL_RENDERER, GLES20.GL_VERSION, GLES20.GL_EXTENSIONS,
        GLES20.GL_SHADING_LANGUAGE_VERSION}) {
      // ES 1 has no shading language.
      named &= GLES20.glGetString(name) != null || name == GLES20.GL_SHADING_LANGUAGE_VERSION && version() == 1;
    }
    Say.line("every glGetString answers " + named);
    int shader = GLES20.glCreateShader(GLES20.GL_VERTEX_SHADER);
    Say.line("no log is null " + (GLES20.glGetShaderInfoLog(shader) != null && GLES20.glGetShaderSource(shader) != null
        && GLES20.glGetProgramInfoLog(GLES20.glCreateProgram()) != null));
  }

  @Override
  public void onSurfaceChanged(GL10 gl, int width, int height) {
    Say.line("onSurfaceChanged to the view's size " + (width == view.getWidth() && height == view.getHeight() && width > 0));
    frames = 0;
  }

  @Override
  public void onDrawFrame(GL10 gl) {
    gl.glClearColor(0f, 1f, 0f, 1f);
    gl.glClear(GL10.GL_COLOR_BUFFER_BIT);
    frames++;
    if (frames == 1 && !resumedOnce && !GLES20.glGetString(GLES20.GL_VERSION).contains("stub")) {  // a real GL: read it back
      gl.glClearColor(1f, 0f, 0f, 1f);
      gl.glClear(GL10.GL_COLOR_BUFFER_BIT);
      java.nio.ByteBuffer pixel = java.nio.ByteBuffer.allocateDirect(4);
      gl.glReadPixels(0, 0, 1, 1, GL10.GL_RGBA, GL10.GL_UNSIGNED_BYTE, pixel);
      android.util.Log.i("replacedpixel", (pixel.get(0) & 255) + "," + (pixel.get(1) & 255));
    }
    // The swap before this frame read the window's pixels: an app that checks must find no error of that.
    if (frames == 2) Say.line("no error after a swap " + (GLES20.glGetError() == GLES20.GL_NO_ERROR));
    if (frames == 1) first = System.nanoTime();  // real time: an instance's SystemClock moves with its main loop
    if (frames != 61) return;
    long ms = (System.nanoTime() - first) / 1_000_000;
    // eglSwapBuffers waits for the display: 60 frames are 500 ms at 120 Hz and 1000 at 60, never a spinning thread's 1 ms.
    Say.line("60 frames paced by the display " + (ms >= 400 && ms < 20000) + (ms >= 400 && ms < 20000 ? "" : ": " + ms + " ms"));
    runOnUiThread(this::next);
  }

  private void next() {
    // The stand-in (without --gles on) draws nothing to show.
    android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(view.getWidth(), view.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
    view.draw(new android.graphics.Canvas(b));
    int expected = version.startsWith("OpenGL ES") && !version.contains("stub") ? android.graphics.Color.GREEN : 0;
    Say.line("shows what a real GL drew " + (b.getPixel(b.getWidth() / 2, b.getHeight() / 2) == expected));
    if (!resumedOnce) {
      resumedOnce = true;
      view.onPause();  // returns once the GL thread has stopped
      Say.line("paused");  // before onResume, which lets the GL thread speak at once
      view.onResume();
      return;
    }
    setContentView(new android.view.View(this));
    Say.line("removed");
    finishAndRemoveTask();
  }
}
