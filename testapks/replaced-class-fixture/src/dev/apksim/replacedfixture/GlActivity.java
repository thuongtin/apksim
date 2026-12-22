package dev.apksim.replacedfixture;

import android.app.Activity;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;
import javax.microedition.khronos.opengles.GL11;
import javax.microedition.khronos.opengles.GL11ExtensionPack;

/** A GLSurfaceView that draws all the time, is paused and resumed as an activity does, and then removed. */
public class GlActivity extends Activity implements GLSurfaceView.Renderer {
  private GLSurfaceView view;
  private boolean resumedOnce;
  private int frames;
  private long first;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    view = new GLSurfaceView(this);
    view.setEGLContextClientVersion(2);
    view.setRenderer(this);
    setContentView(view);
    Say.line("GLSurfaceView made");
  }

  @Override
  public void onSurfaceCreated(GL10 gl, EGLConfig config) {
    Say.line("onSurfaceCreated on " + (Thread.currentThread() == getMainLooper().getThread() ? "the main thread" : "a GL thread"));
    String version = GLES20.glGetString(GLES20.GL_VERSION);
    android.util.Log.i("replacedversion", String.valueOf(version));
    // An OpenGL ES 1 renderer's calls, on the argument it is given (null once, which ended the app).
    gl.glEnable(GL10.GL_TEXTURE_2D);
    gl.glMatrixMode(GL10.GL_PROJECTION);
    gl.glLoadIdentity();
    android.opengl.GLU.gluPerspective(gl, 45f, 1f, 0.1f, 100f);
    gl.glDrawArrays(GL10.GL_TRIANGLES, 0, 3);
    Say.line("its GL10 has GL11 " + (gl instanceof GL11 && gl instanceof GL11ExtensionPack)
        + ", the same version " + java.util.Objects.equals(version, gl.glGetString(GL10.GL_VERSION))
        + ", no error " + (gl.glGetError() == GL10.GL_NO_ERROR));
    boolean named = true;
    for (int name : new int[] {GLES20.GL_VENDOR, GLES20.GL_RENDERER, GLES20.GL_VERSION, GLES20.GL_EXTENSIONS,
        GLES20.GL_SHADING_LANGUAGE_VERSION}) {
      named &= GLES20.glGetString(name) != null;
    }
    Say.line("every glGetString answers " + named);
  }

  @Override
  public void onSurfaceChanged(GL10 gl, int width, int height) {
    Say.line("onSurfaceChanged to the view's size " + (width == view.getWidth() && height == view.getHeight() && width > 0));
    frames = 0;
  }

  @Override
  public void onDrawFrame(GL10 gl) {
    GLES20.glClearColor(0f, 1f, 0f, 1f);
    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
    frames++;
    if (frames == 1 && !resumedOnce && !GLES20.glGetString(GLES20.GL_VERSION).contains("stub")) {  // a real GL: read it back
      gl.glClearColor(1f, 0f, 0f, 1f);
      gl.glClear(GL10.GL_COLOR_BUFFER_BIT);
      java.nio.ByteBuffer pixel = java.nio.ByteBuffer.allocateDirect(4);
      gl.glReadPixels(0, 0, 1, 1, GL10.GL_RGBA, GL10.GL_UNSIGNED_BYTE, pixel);
      android.util.Log.i("replacedpixel", (pixel.get(0) & 255) + "," + (pixel.get(1) & 255));
    }
    if (frames == 1) first = System.nanoTime();  // real time: an instance's SystemClock moves with its main loop
    if (frames != 61) return;
    long ms = (System.nanoTime() - first) / 1_000_000;
    // eglSwapBuffers waits for the display: 60 frames are 500 ms at 120 Hz and 1000 at 60, never a spinning thread's 1 ms.
    Say.line("60 frames paced by the display " + (ms >= 400 && ms < 20000) + (ms >= 400 && ms < 20000 ? "" : ": " + ms + " ms"));
    runOnUiThread(this::next);
  }

  private void next() {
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
