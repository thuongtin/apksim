package dev.apksim.composeapp

import android.content.Context
import android.content.pm.PackageManager
import android.os.storage.StorageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** What a list of the installed apps reads of each (Obtainium's): the volume it is on, and no group ids unless asked for. */
@RunWith(AndroidJUnit4::class)
class InstalledPackagesTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()

  @Test
  fun everyAppIsOnAVolume() {
    assertEquals(StorageManager.UUID_DEFAULT, context.applicationInfo.storageUuid)
    for (p in context.packageManager.getInstalledPackages(0)) {
      p.applicationInfo?.let { assertNotNull(p.packageName, it.storageUuid) }
    }
  }

  @Test
  fun groupIdsComeOnlyWhenAskedFor() {
    val pm = context.packageManager
    assertNull(pm.getPackageInfo(context.packageName, 0).gids)
    assertNull(pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0)).gids)
    val listed = pm.getInstalledPackages(0) + pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
    for (p in listed) assertNull(p.packageName, p.gids)
    @Suppress("DEPRECATION")
    assertNotNull(pm.getPackageInfo(context.packageName, PackageManager.GET_GIDS).gids)
  }

  /** Asking who holds a permission, without GET_GIDS, takes nothing from what is answered later with it. */
  @Test
  @Suppress("DEPRECATION")
  fun askingForPermissionHoldersKeepsGroupIds() {
    val pm = context.packageManager
    fun own() = pm.getPackageInfo(context.packageName, PackageManager.GET_GIDS).gids?.toList()
    val before = own()
    assertNotNull(before)
    val held = pm.getPackagesHoldingPermissions(arrayOf(android.Manifest.permission.INTERNET), 0)
    assertNull(held.single { it.packageName == context.packageName }.gids)
    assertEquals(before, own())
    val listed = pm.getInstalledPackages(PackageManager.GET_GIDS).single { it.packageName == context.packageName }
    assertEquals(before, listed.gids?.toList())
  }
}
