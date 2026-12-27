@file:Suppress("DEPRECATION")

package dev.apksim.composeapp

import android.hardware.Camera
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** android.hardware.Camera on a device that says it has no camera, which apksim is: opening one fails, as on Android. */
@RunWith(AndroidJUnit4::class)
class LegacyCameraTest {
  @Test fun aCameraThatIsNotThereDoesNotOpen() {
    assumeTrue("a device without cameras", Camera.getNumberOfCameras() == 0)
    assertNull("no back camera", Camera.open())
    for (id in intArrayOf(-1, 0, 1)) {
      val open = assertThrows("camera $id", RuntimeException::class.java) { Camera.open(id) }
      assertEquals("Fail to connect to camera service", open.message)
      val info = assertThrows("info of $id", RuntimeException::class.java) { Camera.getCameraInfo(id, Camera.CameraInfo()) }
      assertEquals("Fail to get camera info", info.message)
    }
  }
}
