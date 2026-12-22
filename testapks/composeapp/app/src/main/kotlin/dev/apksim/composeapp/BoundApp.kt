package dev.apksim.composeapp

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import java.io.File

/** What code of the app that has no Context yet finds of it: the static initializers of [ComposeApp] and its factory. */
object BoundApp {
  /**
   * The app the process is bound to, from ActivityThread.mBoundApplication.info (its LoadedApk): whether its APK is
   * there, how many starts its data folder has counted (SlotStateActivity.countStart), and whether the package manager
   * knows it. The fields are not SDK ones.
   */
  @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
  fun describe(): String = try {
    val threads = Class.forName("android.app.ActivityThread")
    val thread = threads.getMethod("currentActivityThread").invoke(null)
    val data = threads.getDeclaredField("mBoundApplication").apply { isAccessible = true }.get(thread)!!
    val apk = data.javaClass.getDeclaredField("info").apply { isAccessible = true }.get(data)
    if (apk == null) "no LoadedApk" else {
      val info = apk.javaClass.getMethod("getApplicationInfo").invoke(apk) as ApplicationInfo
      val starts = File(info.dataDir, "files/${SlotStateActivity.STARTS}").takeIf { it.exists() }?.readText()
      val system = threads.getMethod("getSystemContext").invoke(thread) as Context
      val installed = try { system.packageManager.getPackageInfo(info.packageName, 0).versionName != null } catch (e: Exception) { "$e" }
      "${info.packageName} apk=${File(info.sourceDir).isFile} starts=${starts ?: 0} installed=$installed"
    }
  } catch (e: Exception) {
    "$e"
  }
}
