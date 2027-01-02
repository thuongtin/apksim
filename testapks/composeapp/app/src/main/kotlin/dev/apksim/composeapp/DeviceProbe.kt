package dev.apksim.composeapp

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SecurityStateManager
import android.provider.Settings
import android.telephony.TelephonyManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.io.InputStream
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLStreamHandler
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * Every way this app has to ask what device it is on, logged as "STAGE SURFACE KEY=VALUE" lines. With
 * `--env DEVICE_PROBE=true` (either engine) or `--jvm -Ddev.apksim.testapp.device_probe=true` ComposeApp runs it in attachBaseContext, in
 * onCreate and with the first activity as it resumes, and scripts/check-device-identity.py compares the surfaces with
 * one another and with the device's table.
 */
object DeviceProbe {
  private const val ASKED = "dev.apksim.testapp.device_probe"
  private const val TAG = "DeviceProbe"

  fun asked() = System.getenv("DEVICE_PROBE").toBoolean() || System.getProperty(ASKED).toBoolean()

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

  /**
   * With `--env DEVICE_PROBE_BLUETOOTH=adapter` or `manager`, in onCreate: the Bluetooth adapter's name by that way, the
   * process's first question about Bluetooth, then by the other ("create bluetooth WAY=NAME"); then a name the app gives
   * it, read back the same two ways ("named.WAY"), and whether the adapter is on ("on"). With `attach`, the adapter's
   * name in attachBaseContext too, before the application's setup ("attach bluetooth adapter=NAME"), then as `adapter`.
   */
  @Suppress("DEPRECATION")
  @SuppressLint("MissingPermission")
  fun bluetooth(context: Context) {
    val asked = System.getenv("DEVICE_PROBE_BLUETOOTH") ?: return
    val first = if (asked == "attach") "adapter" else asked
    val ways = mapOf<String, () -> android.bluetooth.BluetoothAdapter?>(
      "adapter" to { android.bluetooth.BluetoothAdapter.getDefaultAdapter() },
      "manager" to { context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter })
    val order = listOf(first) + (ways.keys - first)
    fun read(prefix: String) {
      for (way in order) Log.i(TAG, "create bluetooth $prefix$way=${try { ways.getValue(way)()?.name ?: "<null>" } catch (e: Throwable) { "<$e>" }}")
    }
    read("")
    Log.i(TAG, "create bluetooth on=${try { ways.getValue(first)()?.isEnabled } catch (e: Throwable) { "<$e>" }}")
    ways.getValue(first)()?.setName("Named by the app")
    read("named.")
  }

  @Suppress("DEPRECATION")
  @SuppressLint("MissingPermission")
  fun bluetoothInAttach() {
    if (System.getenv("DEVICE_PROBE_BLUETOOTH") != "attach") return
    val name = try { android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.name ?: "<null>" } catch (e: Throwable) { "<$e>" }
    Log.i(TAG, "attach bluetooth adapter=$name")
  }

  /** Every folder and file the app is told it has, by each way to ask, as the app reads it and as its canonical path. */
  private fun paths(context: Context): Map<String, String?> {
    val db = context.openOrCreateDatabase("apksim-probe.db", Context.MODE_PRIVATE, null)
    val sqlite = db.path
    db.close()
    context.deleteDatabase("apksim-probe.db")
    val info = context.applicationInfo
    val files = mapOf(
      "dataDir" to context.dataDir, "filesDir" to context.filesDir, "cacheDir" to context.cacheDir,
      "noBackupFilesDir" to context.noBackupFilesDir, "codeCacheDir" to context.codeCacheDir,
      "databasePath" to context.getDatabasePath("a.db"), "dir" to context.getDir("a", Context.MODE_PRIVATE),
      "externalFilesDir" to context.getExternalFilesDir(null), "externalCacheDir" to context.externalCacheDir,
      "obbDir" to context.obbDir, "protected.filesDir" to context.createDeviceProtectedStorageContext().filesDir,
      "env.data" to android.os.Environment.getDataDirectory(), "env.external" to android.os.Environment.getExternalStorageDirectory(),
      "env.downloadCache" to android.os.Environment.getDownloadCacheDirectory(), "env.root" to android.os.Environment.getRootDirectory(),
    )
    return buildMap {
      for ((key, file) in files) {
        put(key, file?.absolutePath)
        put("canonical.$key", file?.canonicalPath)
      }
      put("info.dataDir", info.dataDir)
      put("info.deviceProtectedDataDir", info.deviceProtectedDataDir)
      put("info.sourceDir", info.sourceDir)
      put("info.publicSourceDir", info.publicSourceDir)
      put("info.nativeLibraryDir", info.nativeLibraryDir)
      put("canonical.info.sourceDir", info.sourceDir?.let { File(it).canonicalPath })
      put("packageCodePath", context.packageCodePath)
      put("packageResourcePath", context.packageResourcePath)
      put("sqlite", sqlite)
      put("java.io.tmpdir", System.getProperty("java.io.tmpdir"))
      put("tempFile", File.createTempFile("probe", null).also { it.delete() }.absolutePath)
      put("cwd", File("").absolutePath)
      for (name in ENGINE) {
        val key = "robolectric.$name"
        put("property.$name", System.getProperty(key))
        // The other ways to one. Each is "<null>" where the property is not there.
        put("property.$name.boolean", if (java.lang.Boolean.getBoolean(key)) "true" else null)
        put("property.$name.integer", (Integer.getInteger(key) ?: Integer.getInteger(key, null as Int?))?.toString())
        put("property.$name.integerOr", Integer.getInteger(key, -1).takeIf { it != -1 }?.toString())
        put("property.$name.long", (java.lang.Long.getLong(key) ?: java.lang.Long.getLong(key, null as Long?))?.toString())
        put("property.$name.longOr", java.lang.Long.getLong(key, -1L).takeIf { it != -1L }?.toString())
      }
      // What setting or clearing one says was there: nothing. Then these are the app's, and gone again.
      for (key in listOf("robolectric.apksim.probe", "jdk.debug")) {
        put("property.$key.set", System.setProperty(key, "1"))
        System.clearProperty(key)
      }
      // The same of two of the engine's own, which are gone afterwards: ART has neither, so none may be left there.
      put("property.offline.set", System.setProperty("robolectric.offline", "true"))
      put("property.offline.readback", System.getProperty("robolectric.offline"))
      put("property.offline.propsReadback", System.getProperties().getProperty("robolectric.offline"))
      put("property.offline.cleared", System.clearProperty("robolectric.offline"))
      put("property.offline.afterClear", System.getProperty("robolectric.offline"))
      put("property.enabledSdks.cleared", System.clearProperty("robolectric.enabledSdks"))
      // System.getProperties() must not reveal robolectric.* through any traversal, and writes must round-trip.
      val props = System.getProperties()
      put("property.props.names", props.stringPropertyNames().firstOrNull { it.contains("robolectric", ignoreCase = true) })
      put("property.props.entries", props.entries.firstOrNull { (k, v) ->
        k.toString().contains("robolectric", ignoreCase = true) || v.toString().contains("robolectric", ignoreCase = true)
      }?.let { "${it.key}=${it.value}" })
      val listOut = java.io.StringWriter().also { props.list(java.io.PrintWriter(it)) }.toString()
      put("property.props.list", if (listOut.contains("robolectric", ignoreCase = true)) "leaked" else null)
      val storeOut = java.io.StringWriter().also { props.store(it, null) }.toString()
      put("property.props.store", if (storeOut.contains("robolectric", ignoreCase = true)) "leaked" else null)
      put("props.os.name", props.getProperty("os.name"))
      put("props.java.vm.name", props.getProperty("java.vm.name"))
      props.setProperty("apksim.probe.view", "v1")
      put("props.view.write", System.getProperty("apksim.probe.view"))
      put("props.view.remove", props.remove("apksim.probe.view")?.toString())
      // Replacing them all and putting the old ones back, as a test does: nothing is cleared by hand.
      val tmp = System.getProperty("java.io.tmpdir")
      for ((form, defaulted) in listOf("empty" to false, "wrapped" to true)) {
        val old = System.getProperties()
        System.setProperties(if (defaulted) java.util.Properties(old) else java.util.Properties())
        System.setProperty("apksim.probe.$form", "v2")
        val meanwhile = System.getProperty("apksim.probe.$form")
        System.setProperties(old)
        put("props.$form.meanwhile", meanwhile)
        put("props.$form.left", System.getProperty("apksim.probe.$form"))
        put("props.$form.tmpdir", (System.getProperty("java.io.tmpdir") == tmp).toString())
      }
    }
  }

  /** The switches of the default engine: no device has them. */
  private val ENGINE = listOf("dependency.dir", "enabledSdks", "installFakeMediaProvider", "nativeruntime.fontdir",
    "offline", "pixelCopyRenderMode", "windowManager.useRequestedSize")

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
    // And every text field of Build, those no line above names too.
    for (type in listOf(Build::class.java, Build.VERSION::class.java)) {
      for (field in type.fields) {
        if (!Modifier.isStatic(field.modifiers) || field.type != String::class.java) continue
        line("fields", (if (type == Build::class.java) "" else "VERSION.") + field.name, field.get(null))
      }
    }
    line("fields", "RADIO", Build.getRadioVersion())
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
    paths(context).forEach { (key, value) -> line("paths", key, value) }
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
    if (stage != "activity") {
      Log.i(TAG, "$stage done")
      return
    }
    others(context)
    page(context) { said ->
      said.forEach { (key, value) -> line("webview", key, value) }
      thread(name = "device-probe-http") {
        agents().forEach { (key, value) -> line("http", key, value) }
        offline(context).forEach { (key, value) -> line("offline", key, value) }  // last: nothing brings the network back
        Log.i(TAG, "$stage done")
      }
    }
  }

  /** The User-Agent that DEVICE_PROBE_SERVER, which answers with it, gets from HttpURLConnection: as it is, with the app's own, and after the app set http.agent. */
  private fun agents(): Map<String, String> {
    val server = System.getenv("DEVICE_PROBE_SERVER") ?: return emptyMap()
    fun sent(set: (HttpURLConnection) -> Unit): String = try {
      (URL(server).openConnection() as HttpURLConnection).run { set(this); inputStream.bufferedReader().readText() }
    } catch (e: Exception) { e.toString() }
    fun asked(text: () -> String): String = try { text() } catch (e: Exception) { e.toString() }
    val agent = System.getProperty("http.agent")
    val said = linkedMapOf("sent" to sent {}, "own" to sent { it.addRequestProperty("User-Agent", "own/1") })
    // Android ignores a null value: one header goes, and what was set stays.
    said["nulled"] = sent { it.setRequestProperty("User-Agent", null) }
    said["kept"] = sent {
      it.setRequestProperty("User-Agent", "own/1")
      it.setRequestProperty("User-Agent", null)
      it.addRequestProperty("User-Agent", null)
    }
    said["unset"] = asked {
      val c = URL(server).openConnection() as HttpURLConnection
      c.setRequestProperty("X-Null", null)
      c.requestProperties.containsKey("X-Null").toString()
    }
    // Those that open the address themselves.
    said["stream"] = asked { URL(server).openStream().bufferedReader().readText() }
    said["content"] = asked { (URL(server).content as InputStream).bufferedReader().readText() }
    said["typed"] = asked { (URL(server).getContent(arrayOf<Class<*>>(InputStream::class.java)) as InputStream).bufferedReader().readText() }
    said["document"] = asked { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(server + "xml").documentElement.textContent }
    // The same of an address only --network-host leads to.
    said["routed.content"] = asked { (URL(ROUTED).content as InputStream).bufferedReader().readText() }
    said["routed.typed"] = asked { (URL(ROUTED).getContent(arrayOf<Class<*>>(InputStream::class.java)) as InputStream).bufferedReader().readText() }
    said["date"] = sent { it.date }  // the first thing asked of it sends the request
    System.setProperty("http.agent", "changed/1")
    said["changed"] = sent {}
    // A connection class of the app's own, as Cronet's: it names itself, and nobody names it.
    said["theirs"] = asked { URL(null, server, Theirs).openStream().bufferedReader().readText() }
    said["theirs.opened"] = asked { URL(null, server, Theirs).openConnection().getInputStream().bufferedReader().readText() }
    System.clearProperty("http.agent")
    said["cleared"] = asked { URL(ROUTED).openStream().bufferedReader().readText() }
    if (agent != null) System.setProperty("http.agent", agent)
    said["back"] = sent {}
    return said
  }

  /** The host that the check's launch sends to its server (--network-host). */
  private const val ROUTED = "http://probe.test/"

  private object Theirs : URLStreamHandler() {
    override fun openConnection(u: URL) = object : HttpURLConnection(u) {
      override fun connect() {}
      override fun disconnect() {}
      override fun usingProxy() = false
      override fun getInputStream() = (getRequestProperty("User-Agent") ?: "none").byteInputStream()
    }
  }

  /** What the getters without a checked exception say of a connection that was opened before the network went, which the server sees to. */
  private fun offline(context: Context): Map<String, String> {
    val server = System.getenv("DEVICE_PROBE_SERVER") ?: return emptyMap()
    val names = mapOf("loopback" to server, "name" to ROUTED)
    val open = names.mapValues { (_, url) -> List(10) { URL(url).openConnection() as HttpURLConnection } }
    val secure = URL("https://device-probe.invalid/").openConnection() as javax.net.ssl.HttpsURLConnection
    val said = linkedMapOf<String, String>()
    try {
      URL(server + "offline").openStream().use { it.readBytes() }
    } catch (e: java.io.IOException) {}  // it went before the answer was read
    val network = context.getSystemService(android.net.ConnectivityManager::class.java)
    val end = System.nanoTime() + 5_000_000_000
    while (network.activeNetwork != null && System.nanoTime() < end) Thread.sleep(20)
    said["network"] = if (network.activeNetwork == null) "gone" else "there"
    for ((name, c) in open) {
      fun ask(key: String, get: () -> Any?) { said["$name.$key"] = try { get().toString() } catch (e: Exception) { e.toString() } }
      ask("date") { c[0].date }
      ask("expiration") { c[1].expiration }
      ask("modified") { c[2].lastModified }
      ask("encoding") { c[3].contentEncoding }
      ask("header") { c[4].getHeaderField("Content-Type") }
      ask("first") { c[5].getHeaderField(1) }
      ask("type") { c[6].contentType }
      ask("length") { c[7].contentLength }
      ask("number") { c[8].getHeaderFieldInt("Content-Length", -7) }
      ask("headers") { c[9].headerFields.size }
    }
    // Often enough that an engine's faster call path takes over from its first one.
    fun often(key: String, get: () -> Any?) { said["secure.$key"] = try { List(300) { get().toString() }.toSet().toString() } catch (e: Exception) { e.toString() } }
    often("header") { secure.getHeaderField("Content-Type") }
    often("length") { secure.contentLength }
    often("date") { secure.date }
    return said
  }

  /** What a page's scripts read: in the page, in a frame of it, in a worker and in a worker's own worker. */
  private const val PAGE = """<!doctype html><script>
    const read = 'JSON.stringify({processors: navigator.hardwareConcurrency, memory: navigator.deviceMemory, platform: navigator.platform})', said = {page: JSON.parse(eval(read))};
    const url = code => URL.createObjectURL(new Blob([code]));
    const worker = `postMessage(${"$"}{read})`, outer = `new Worker("${"$"}{url(worker)}").onmessage = e => postMessage(e.data)`;
    const ask = (where, code) => new Promise(done => {
      const w = new Worker(url(code));
      w.onmessage = e => { said[where] = JSON.parse(e.data); done(); };
      w.onerror = () => done();
    });
    const frame = () => new Promise(done => {
      const f = document.createElement('iframe');
      f.srcdoc = '<p>frame</p>';
      f.onload = () => { said.frame = JSON.parse(f.contentWindow.eval(read)); done(); };
      document.body.append(f);
    });
    const late = new Promise(done => setTimeout(done, 5000));
    onload = async () => {
      await Promise.race([late, Promise.all([frame(), ask('worker', worker), ask('nested', outer)])]);
      document.title = 'said ' + JSON.stringify(said);
    };
    </script><body>"""

  /** DONE with "page.processors" to its value and so on, or with "engine" to why there is no page that runs scripts. */
  @SuppressLint("SetJavaScriptEnabled")
  private fun page(context: Context, done: (Map<String, Any?>) -> Unit) {
    val main = Handler(Looper.getMainLooper())
    var view: WebView? = null
    var answered = false
    fun answer(said: Map<String, Any?>) {
      if (answered) return
      answered = true
      done(said)
      main.post { view?.destroy() }
    }
    try {
      view = WebView(context).apply {
        settings.javaScriptEnabled = true
        webViewClient = object : WebViewClient() {
          override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) =
            answer(mapOf("engine" to error.description))
        }
        webChromeClient = object : WebChromeClient() {
          override fun onReceivedTitle(view: WebView, title: String?) {
            if (title?.startsWith("said ") != true) return
            val said = JSONObject(title.substring(5))
            answer(said.keys().asSequence().flatMap { where ->
              val of = said.getJSONObject(where)
              of.keys().asSequence().map { "$where.$it" to of.get(it) }
            }.toMap())
          }
        }
        loadDataWithBaseURL("https://probe.example/", PAGE, "text/html", "utf-8", null)
      }
    } catch (e: Throwable) {
      answer(mapOf("engine" to e))
    }
    main.postDelayed({ answer(mapOf("engine" to "no answer")) }, 15_000)
  }

  /** What an app asks for once it runs: each on its own, so that one an engine lacks does not take the others with it. */
  private fun others(context: Context) {
    fun line(surface: String, key: String, value: () -> Any?) {
      Log.i(TAG, "activity $surface $key=${try { value() ?: "<null>" } catch (e: Throwable) { "<$e>" }}")
    }
    line("settings", "device_name") { Settings.Global.getString(context.contentResolver, "device_name") }
    line("settings", "bluetooth.adapter") { context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.name }
    line("settings", "bluetooth_name") { Settings.Secure.getString(context.contentResolver, "bluetooth_name") }
    line("webview", "user.agent") { WebSettings.getDefaultUserAgent(context) }
    line("package", "features") {
      context.packageManager.systemAvailableFeatures.mapNotNull { it.name }.sorted().joinToString(",")
    }
    val phone = context.getSystemService(TelephonyManager::class.java)
    line("telephony", "type") { phone?.phoneType }
    line("telephony", "operator") { phone?.networkOperatorName }
    line("telephony", "numeric") { phone?.networkOperator }
    line("telephony", "sim.state") { phone?.simState }
    line("telephony", "manufacturer.code") { phone?.manufacturerCode }
    val gl = try { gl() } catch (e: Throwable) { listOf("<$e>") }
    line("gl", "vendor") { gl[0] }
    line("gl", "renderer") { gl.getOrNull(1) }
    line("gl", "version") { gl.getOrNull(2) }
  }

  /** The vendor, renderer and version of OpenGL ES, in a context of its own over a 1x1 buffer. */
  private fun gl(): List<String?> {
    val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
    val configs = arrayOfNulls<EGLConfig>(1)
    EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE,
      EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, configs, 0, 1, IntArray(1), 0)
    val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
      intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
    val surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
    EGL14.eglMakeCurrent(display, surface, surface, context)
    try {
      return listOf(GLES20.GL_VENDOR, GLES20.GL_RENDERER, GLES20.GL_VERSION).map(GLES20::glGetString)
    } finally {
      EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
      EGL14.eglDestroySurface(display, surface)
      EGL14.eglDestroyContext(display, context)
    }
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
