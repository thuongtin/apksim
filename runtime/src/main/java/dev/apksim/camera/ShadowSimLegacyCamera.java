package dev.apksim.camera;

import android.hardware.Camera;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowCamera;

/**
 * A legacy {@code android.hardware.Camera} that is not there does not open. Robolectric's answers any number with a
 * camera that takes no picture, while its own count says 0 (apksim has no legacy camera, `--camera fake` is Camera2's),
 * so an app showed an empty viewfinder and recorded a file without pictures instead of saying it found no camera. A
 * camera a test registers (`ShadowCamera.addCameraInfo`) opens as before.
 */
@Implements(Camera.class)
public class ShadowSimLegacyCamera extends ShadowCamera {
  /** The first back camera, or null, as Camera.open() documents. */
  @Implementation
  protected static Camera open() {
    Camera.CameraInfo info = new Camera.CameraInfo();
    for (int id = 0; id < Camera.getNumberOfCameras(); id++) {
      Camera.getCameraInfo(id, info);
      if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return Camera.open(id);
    }
    return null;
  }

  @Implementation
  protected static Camera open(int cameraId) {
    if (!exists(cameraId)) throw new RuntimeException("Fail to connect to camera service");
    return ShadowCamera.open(cameraId);
  }

  @Implementation
  protected static void getCameraInfo(int cameraId, Camera.CameraInfo cameraInfo) {
    if (!exists(cameraId)) throw new RuntimeException("Fail to get camera info");
    ShadowCamera.getCameraInfo(cameraId, cameraInfo);
  }

  private static boolean exists(int cameraId) {
    return cameraId >= 0 && cameraId < Camera.getNumberOfCameras();
  }
}
