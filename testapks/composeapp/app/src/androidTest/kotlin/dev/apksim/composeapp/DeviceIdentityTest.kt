package dev.apksim.composeapp

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The device's serial, system features and Build fields, set before Application.onCreate (apksim's --serial,
 * --feature, --build). Without them the serial is a device-like default; with them (CI runs this class with
 * `-e serial S -e feature F -e model M` and the same launch options) it is exactly what was given, for adb's shell: an
 * app is refused it, as on a device. apksim only: the shell of a device has another serial.
 */
@RunWith(AndroidJUnit4::class)
@SuppressLint("HardwareIds", "MissingPermission")
class DeviceIdentityTest {
  private val args = InstrumentationRegistry.getArguments()

  private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString().trim() }

  @Before
  fun onApksimOnly() {
    assumeTrue("apksim's device identity", Build.FINGERPRINT == "robolectric")
  }

  @Test
  @Suppress("DEPRECATION")
  fun theSerialIsTheShellsAndIsRefusedToTheApp() {
    val refused = assertThrows(SecurityException::class.java) { Build.getSerial() }
    assertTrue("$refused", refused.message!!.contains("device identifiers"))
    assertEquals("Build.getSerial() in the Application's constructor", "refused", ComposeApp.serialAtConstruction)
    assertNull("Build.getSerial() in Application.onCreate", ComposeApp.serialAtCreate)
    assertEquals(Build.UNKNOWN, Build.SERIAL)
    val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
    for (key in listOf("ro.serialno", "ro.boot.serialno")) {
      assertEquals(key, "", get.invoke(null, key))
      assertEquals(key, shell("getprop ro.serialno"), shell("getprop $key"))
    }
    val serial = shell("getprop ro.serialno")
    val expected = args.getString("serial")
    if (expected != null) {
      assertEquals(expected, serial)
    } else {
      assertTrue("16 letters and digits: $serial", serial.matches(Regex("[A-Z][0-9][A-Z0-9]{14}")))
    }
  }

  @Test
  fun aFeatureGivenAtLaunchIsThereBeforeTheApplicationStarts() {
    val feature = args.getString("feature")
    assumeTrue("run with -e feature NAME and --feature NAME", feature != null)
    val pm = InstrumentationRegistry.getInstrumentation().targetContext.packageManager
    assertTrue(feature, pm.hasSystemFeature(feature!!))
    if (feature == PackageManager.FEATURE_CAMERA_ANY) assertEquals(true, ComposeApp.cameraAnyAtCreate)
  }

  @Test
  fun aDefaultFeatureTakenAwayAtLaunchIsGone() {
    val feature = args.getString("absentFeature")
    assumeTrue("run with -e absentFeature NAME and --feature NAME=false", feature != null)
    val pm = InstrumentationRegistry.getInstrumentation().targetContext.packageManager
    assertFalse(feature, pm.hasSystemFeature(feature!!))
    assertFalse(feature, pm.systemAvailableFeatures.any { it.name == feature })
  }

  @Test
  fun bluetoothOffAtLaunchIsOffBeforeTheApplicationStarts() {
    assumeTrue("run with -e bluetooth off and --bluetooth off", args.getString("bluetooth") == "off")
    val adapter = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(BluetoothManager::class.java).adapter
    assertFalse(adapter.isEnabled)
    assertEquals(BluetoothAdapter.STATE_OFF, adapter.state)
    assertEquals(false, ComposeApp.bluetoothOnAtCreate)
  }

  @Test
  fun aBuildFieldGivenAtLaunchIsThereBeforeTheApplicationStarts() {
    val model = args.getString("model")
    assumeTrue("run with -e model M and --build MODEL=M", model != null)
    assertEquals(model, Build.MODEL)
    assertEquals(model, ComposeApp.modelAtCreate)
  }
}
