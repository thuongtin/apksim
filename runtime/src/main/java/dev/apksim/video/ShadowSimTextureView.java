package dev.apksim.video;

import static org.robolectric.util.reflector.Reflector.reflector;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowTextureView;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.reflector.Direct;
import org.robolectric.util.reflector.ForType;

/**
 * A TextureView that works without GL texture layers. On a device the view gets its SurfaceTexture when its
 * layer is first made, during draw; here the same happens, but the SurfaceTexture is only a name for
 * {@link VideoSurfaces}, and the view draws the latest picture published under it, stretched to its bounds. One the app
 * gives it (setSurfaceTexture) becomes such a name at the same moment, with the last frame it has.
 */
@Implements(TextureView.class)
public class ShadowSimTextureView extends ShadowTextureView {
  private static final Paint FILTER = new Paint(Paint.FILTER_BITMAP_FLAG);

  @RealObject private TextureView real;

  private SurfaceTexture surface() {
    return ReflectionHelpers.getField(real, "mSurface");
  }

  private SurfaceTexture ensureSurface() {
    SurfaceTexture s = surface();
    if (real.getWidth() <= 0 || real.getHeight() <= 0) return s;
    if (s != null) {
      if (VideoSurfaces.viewOf(s) != real && ShadowSimSurfaceTexture.open(s)) VideoSurfaces.attachGiven(s, real);
      return s;
    }
    s = new SurfaceTexture(false);
    VideoSurfaces.attach(s, real);  // before a thread that draws can see it
    ReflectionHelpers.setField(real, "mSurface", s);
    TextureView.SurfaceTextureListener l = ReflectionHelpers.getField(real, "mListener");
    if (l != null) l.onSurfaceTextureAvailable(s, real.getWidth(), real.getHeight());
    return s;
  }

  /** The view's from its next draw on, as on a device: until then its frames are the app's to read. */
  @Implementation
  protected void setSurfaceTexture(SurfaceTexture texture) {
    SurfaceTexture old = surface();
    reflector(TextureViewReflector.class, real).setSurfaceTexture(texture);
    if (old != null) VideoSurfaces.detach(old, real);
    real.invalidate();
  }

  /**
   * The real one takes the texture's listener away while the view is hidden, and gives it back only to a view with a
   * layer, which none has here: the app's own texture ({@link VideoSurfaces#attachGiven}) would stay silent for good.
   */
  @Implementation
  protected void onVisibilityChanged(View changedView, int visibility) {
    reflector(TextureViewReflector.class, real).onVisibilityChanged(changedView, visibility);
    if (visibility == View.VISIBLE) VideoSurfaces.listenAgain(surface(), real);
  }

  @Implementation
  @Override
  protected void draw(Canvas canvas) {
    VideoSurfaces.withPicture(ensureSurface(), canvas, picture -> {
      // The view's transform (setTransform) maps the content in its bounds, as HWUI applies it to the texture layer: a
      // camera preview (CameraX's PreviewView) turns and scales its picture with it.
      android.graphics.Matrix m = real.getTransform(null);
      int save = canvas.save();
      if (!m.isIdentity()) canvas.concat(m);
      canvas.drawBitmap(PictureFrames.toDraw(real, canvas, picture), null, new Rect(0, 0, real.getWidth(), real.getHeight()), FILTER);
      canvas.restoreToCount(save);
    });
  }

  @Implementation
  protected Bitmap getBitmap(Bitmap bitmap) {
    if (bitmap != null) VideoSurfaces.withPicture(surface(), null, picture -> {
      bitmap.eraseColor(0);
      new Canvas(bitmap).drawBitmap(picture, null, new Rect(0, 0, bitmap.getWidth(), bitmap.getHeight()), FILTER);
    });
    return bitmap;
  }

  /** The Surface lockCanvas draws into: the framework's own way is a native window, which there is none of. */
  private final Object canvasLock = new Object();  // of these three, as the framework's own way has one
  private Surface canvasSurface;
  private SurfaceTexture canvasTexture;
  private Canvas locked;

  @Implementation
  protected Canvas lockCanvas(Rect dirty) {
    synchronized (canvasLock) {
      SurfaceTexture s = surface();
      if (s == null || locked != null) return null;
      if (canvasTexture != s) {
        if (canvasSurface != null) canvasSurface.release();
        canvasSurface = new Surface(s);
        canvasTexture = s;
      }
      return locked = canvasSurface.lockCanvas(dirty);
    }
  }

  @Implementation
  protected void unlockCanvasAndPost(Canvas canvas) {
    synchronized (canvasLock) {
      if (canvas == null || canvas != locked) return;
      locked = null;
      canvasSurface.unlockCanvasAndPost(canvas);
    }
  }

  /** Runs as the view leaves its window: the listener hears the surface is gone, and so does the registry. */
  @Implementation
  protected void releaseSurfaceTexture() {
    PictureFrames.gone(real);
    SurfaceTexture s = surface();
    reflector(TextureViewReflector.class, real).releaseSurfaceTexture();
    synchronized (canvasLock) {  // not around the listener, which may wait for the thread that draws
      if (s != null && VideoSurfaces.viewOf(s) == real) {
        if (ShadowSimSurfaceTexture.open(s)) {  // the listener keeps it, for another view as a rule: with its last picture
          VideoSurfaces.withPicture(s, null, picture -> ShadowSimSurfaceTexture.hold(s, picture));
        }
        VideoSurfaces.detach(s, real);
      }
      if (canvasSurface != null && locked == null) {
        canvasSurface.release();
        canvasSurface = null;
        canvasTexture = null;
      }
    }
  }

  @ForType(TextureView.class)
  interface TextureViewReflector {
    @Direct
    void releaseSurfaceTexture();

    @Direct
    void setSurfaceTexture(SurfaceTexture texture);

    @Direct
    void onVisibilityChanged(View changedView, int visibility);
  }
}
