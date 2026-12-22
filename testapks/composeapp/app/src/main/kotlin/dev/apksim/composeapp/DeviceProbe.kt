package dev.apksim.composeapp

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.SecurityStateManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import java.io.File

/**
 * Every way this app has to ask what device it is on, logged as "STAGE SURFACE KEY=VALUE" lines. With
 * `--jvm -Ddev.apksim.testapp.device_probe=true` (apksim only) ComposeApp runs it in attachBaseContext, in
 * onCreate and with the first activity as it resumes, and scripts/check-device-identity.py compares the surfaces with
 * one another and with the device's table.
 */
object DeviceProbe {
  const val ASKED = "dev.apksim.testapp.device_probe"
  private const val TAG = "DeviceProbe"

  private val PROPERTIES = listOf(
    "ro.product.brand", "ro.product.manufacturer", "ro.product.model", "ro.product.name", "ro.product.device",
    "ro.product.board", "ro.board.platform", "ro.hardware", "ro.soc.manufacturer", "ro.soc.model",
    "ro.product.first_api_level", "ro.build.id", "ro.build.display.id", "ro.build.type", "ro.build.tags", "ro.build.user",
    "ro.build.host", "ro.build.fingerprint", "ro.build.date.utc", "ro.build.version.incremental",
    "ro.build.version.security_patch", "ro.bootloader", "dalvik.vm.heapstartsize", "dalvik.vm.heapgrowthlimit",
    "dalvik.vm.heapsize", "dalvik.vm.heapmaxfree")

  private val JAVA = listOf(
    "os.name", "os.arch", "os.version", "java.vendor", "java.vendor.url", "java.version", "java.home", "java.vm.name",
    "java.vm.vendor", "java.vm.version", "java.vm.specification.name", "java.vm.specification.vendor",
    "java.vm.specification.version", "java.specification.name", "java.specification.vendor", "java.specification.version",
    "java.runtime.name", "java.runtime.version", "java.class.version", "java.class.path", "user.home", "user.dir",
    "user.name", "http.agent", "java.vm.info", "sun.arch.data.model", "jdk.debug")

  /**
   * Once more ("activity") as the first activity resumes, with it as the context; and the display alone ("changed"), from
   * the application's Resources, each time one resumes after that: made again for a rotation or another theme.
   */
  fun logFirstActivity(app: Application) {
    var first = true
    app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
      override fun onActivityResumed(activity: Activity) {
        if (first) log("activity", activity)
        else {
          screen("changed", app)
          Log.i(TAG, "changed done")
        }
        first = false
      }
      override fun onActivityCreated(activity: Activity, state: Bundle?) {}
      override fun onActivityStarted(activity: Activity) {}
      override fun onActivityPaused(activity: Activity) {}
      override fun onActivityStopped(activity: Activity) {}
      override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
      override fun onActivityDestroyed(activity: Activity) {}
    })
  }

  private var setBeforeAsking: String? = null

  /** Before this app asks for any property: one it sets is its own then too, not taken for the host's. */
  fun setBeforeAsking() {
    System.setProperty("jdk.debug", "the app's")
    setBeforeAsking = System.getProperty("jdk.debug")
    System.clearProperty("jdk.debug")
  }

  @SuppressLint("PrivateApi")
  fun log(stage: String, context: Context) {
    fun line(surface: String, key: String, value: Any?) {
      Log.i(TAG, "$stage $surface $key=${value ?: "<null>"}")
    }
    if (stage == "attach") line("javaset", "jdk.debug", setBeforeAsking)
    mapOf(
      "ro.product.brand" to Build.BRAND, "ro.product.manufacturer" to Build.MANUFACTURER, "ro.product.model" to Build.MODEL,
      "ro.product.name" to Build.PRODUCT, "ro.product.device" to Build.DEVICE, "ro.product.board" to Build.BOARD,
      "ro.hardware" to Build.HARDWARE, "ro.soc.manufacturer" to Build.SOC_MANUFACTURER, "ro.soc.model" to Build.SOC_MODEL,
      "ro.build.id" to Build.ID, "ro.build.display.id" to Build.DISPLAY, "ro.build.type" to Build.TYPE,
      "ro.build.tags" to Build.TAGS, "ro.build.user" to Build.USER, "ro.build.host" to Build.HOST,
      "ro.build.fingerprint" to Build.FINGERPRINT, "ro.build.date.utc" to Build.TIME / 1000,
      "ro.build.version.incremental" to Build.VERSION.INCREMENTAL,
      "ro.build.version.security_patch" to Build.VERSION.SECURITY_PATCH, "ro.bootloader" to Build.BOOTLOADER,
    ).forEach { (key, value) -> line("build", key, value) }
    val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
    for (key in PROPERTIES) {
      line("systemproperties", key, get.invoke(null, key))
      line("native", key, LoaderFixture.deviceFact("prop:$key"))
    }
    // A device keeps its serial number from an app: refused, "unknown", and nothing in either way to its property.
    line("serial", "getSerial", try { Build.getSerial() } catch (e: SecurityException) { "refused" })
    @Suppress("DEPRECATION") line("serial", "field", Build.SERIAL)
    for (key in listOf("ro.serialno", "ro.boot.serialno")) {
      line("serial", "systemproperties.$key", get.invoke(null, key))
      line("serial", "native.$key", LoaderFixture.deviceFact("prop:$key"))
    }
    for (key in JAVA) line("java", key, System.getProperty(key))
    val security = context.getSystemService(SecurityStateManager::class.java).globalSecurityState
    line("security", "kernel", security.getString(SecurityStateManager.KEY_KERNEL_VERSION))

    line("native", "cpus", LoaderFixture.deviceFact("cpus"))
    line("native", "affinity", LoaderFixture.deviceFact("affinity"))
    line("native", "memory.kb", LoaderFixture.deviceFact("memory"))
    line("native", "kernel", LoaderFixture.deviceFact("release"))
    line("runtime", "cpus", Runtime.getRuntime().availableProcessors())
    line("runtime", "heap.kb", Runtime.getRuntime().maxMemory() / 1024)
    line("proc", "cpus", File("/proc/cpuinfo").readLines().count { it.startsWith("processor") })
    line("proc", "parts", File("/proc/cpuinfo").readLines().filter { it.startsWith("CPU part") }
      .groupingBy { it.substringAfter(":").trim() }.eachCount().map { (part, n) -> "$n:$part" }.joinToString(","))
    line("proc", "implementers", File("/proc/cpuinfo").readLines().filter { it.startsWith("CPU implementer") }
      .map { it.substringAfter(":").trim() }.distinct().joinToString(","))
    line("proc", "memory.kb", File("/proc/meminfo").readLines().first().filter(Char::isDigit))
    line("sys", "cpu0.max.khz", try {
      File("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq").readText().trim()
    } catch (e: java.io.IOException) { "" })

    val activity = context.getSystemService(ActivityManager::class.java)
    val memory = ActivityManager.MemoryInfo().also(activity::getMemoryInfo)
    line("activitymanager", "memory.kb", memory.totalMem / 1024)
    line("activitymanager", "memory.advertised", memory.advertisedMem)
    line("activitymanager", "available.fits", memory.availMem in 1 until memory.totalMem)
    line("activitymanager", "heap.mb", activity.memoryClass)
    line("activitymanager", "heap.large.mb", activity.largeMemoryClass)

    screen(stage, context)

    line("battery", "design.mah", try {
      val profile = Class.forName("com.android.internal.os.PowerProfile")
      profile.getMethod("getBatteryCapacity").invoke(profile.getConstructor(Context::class.java).newInstance(context))
    } catch (e: ReflectiveOperationException) { e.toString() })
    line("battery", "charge.uah", context.getSystemService(BatteryManager::class.java)
      .getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER))
    // An Application cannot take the sticky intent in attachBaseContext: it has no application context yet.
    if (stage != "attach") {
      val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
      line("battery", "level", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1))
    }
    Log.i(TAG, "$stage done")
  }

  /** The display as the app can ask for it; see [logFirstActivity] for when. */
  private fun screen(stage: String, context: Context) {
    fun line(surface: String, key: String, value: Any?) {
      Log.i(TAG, "$stage $surface $key=${value ?: "<null>"}")
    }
    val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    val metrics = DisplayMetrics()
    @Suppress("DEPRECATION") display.getRealMetrics(metrics)
    line("display", "refresh.hz", display.refreshRate)
    line("display", "mode.hz", display.mode.refreshRate)
    line("display", "xdpi", metrics.xdpi)
    line("display", "ydpi", metrics.ydpi)
    line("resources", "xdpi", context.resources.displayMetrics.xdpi)
    line("display", "size", "${metrics.widthPixels}x${metrics.heightPixels}")
    line("display", "mode.size", "${display.mode.physicalWidth}x${display.mode.physicalHeight}")
    val resources = context.resources.displayMetrics
    line("resources", "size", "${resources.widthPixels}x${resources.heightPixels}")
    val bounds = if (Build.VERSION.SDK_INT >= 30) context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds else null
    line("window", "size", bounds?.run { "${width()}x${height()}" })
  }
}
