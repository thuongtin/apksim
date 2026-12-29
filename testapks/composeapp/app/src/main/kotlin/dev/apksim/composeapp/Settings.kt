package dev.apksim.composeapp

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// The Settings tab, in its own file so its code loads only when the tab opens (launch benchmarks stay as they were).
@Composable
fun SettingsScreen() {
  Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Section("Preferences") {
      var on by remember { mutableStateOf(true) }
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Notifications", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(on, { on = it })
      }
    }
    DeviceFeatures()
    Section("This device") {
      Text("android.os.Build.VERSION.SDK_INT = ${android.os.Build.VERSION.SDK_INT}")
      // The wall clock, in the locale's format: fixed in screenshot tests (apksim `clock ISO`, docs/snapshots.md).
      Text("Now: " + java.time.LocalDateTime.now().format(
        java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM, java.time.format.FormatStyle.SHORT)))
    }
    // Two-finger gestures (apksim: Option-drag, trackpad pinch, `pinch` command).
    var zoom by remember { mutableFloatStateOf(1f) }
    var angle by remember { mutableFloatStateOf(0f) }
    val gestures = rememberTransformableState { z, _, r -> zoom *= z; angle += r }
    Box(
      Modifier.fillMaxWidth().height(200.dp).background(MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.shapes.extraLargeIncreased).transformable(gestures),
      contentAlignment = Alignment.Center,
    ) {
      Text("Pinch: zoom %.2fx, rotation %.0f°".format(zoom, angle), color = MaterialTheme.colorScheme.onTertiaryContainer,
          style = MaterialTheme.typography.titleMediumEmphasized)
    }
    BackgroundAndKeys()
    Section("Media") { ClipPlayer() }
  }
}

/** A device feature's row: the button that uses it, and what came of it. */
@Composable
internal fun FeatureRow(label: String, status: String?, onClick: () -> Unit, more: @Composable RowScope.() -> Unit = {}) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    FilledTonalButton(onClick) { Text(label) }
    more()
    if (status != null) Text(status, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

// Things apksim's simulator features act on: a permission prompt, a notification, the clipboard, location.
@Composable
fun DeviceFeatures() {
  val context = LocalContext.current
  var camera by remember { mutableStateOf("not asked") }
  var location by remember { mutableStateOf("no fix") }
  // Once granted, on a device with a camera (apksim: --camera fake), the CameraX preview screen.
  val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    camera = if (it) "granted" else "denied"
    if (it && context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)) {
      context.startActivity(android.content.Intent(context, CameraActivity::class.java))
    }
  }
  val lm = context.getSystemService(LocationManager::class.java)
  val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
    if (ok) {
      lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f) { l -> location = "%.4f, %.4f".format(l.latitude, l.longitude) }
    } else {
      location = "denied"
    }
  }
  var unlock by remember { mutableStateOf("locked") }
  var picked by remember { mutableStateOf("none") }
  val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
    picked = if (uri == null) "cancelled" else context.contentResolver.query(uri, null, null, null, null)?.use { c ->
      c.moveToFirst()
      val name = c.getString(c.getColumnIndexOrThrow(android.provider.OpenableColumns.DISPLAY_NAME))
      val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().size }
      "$name, $bytes bytes"
    } ?: "unreadable"
  }
  var docCallbacks by remember { mutableStateOf(0) }
  var openedDoc by remember { mutableStateOf("none") }
  val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    docCallbacks++
    openedDoc = if (uri == null) {
      "#$docCallbacks cancelled"
    } else {
      val meta = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        c.moveToFirst()
        val name = c.getString(c.getColumnIndexOrThrow(android.provider.OpenableColumns.DISPLAY_NAME))
        val size = c.getLong(c.getColumnIndexOrThrow(android.provider.OpenableColumns.SIZE))
        name to size
      }
      val body = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
      if (meta != null && body != null) "#$docCallbacks ${meta.first} (${meta.second} bytes) = $body" else "#$docCallbacks unreadable"
    }
  }
  var trip by remember { mutableStateOf("none") }
  val chooseTrip = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
    trip = if (r.resultCode == android.app.Activity.RESULT_OK) r.data?.getStringExtra("trip") ?: "?" else "cancelled"
  }
  Section("Device features") {
    FeatureRow("Camera", "camera: $camera", { askCamera.launch(Manifest.permission.CAMERA) })
    FeatureRow("Locate", "location: $location", { askLocation.launch(Manifest.permission.ACCESS_FINE_LOCATION) })
    FeatureRow("Notify", null, {
      val nm = context.getSystemService(NotificationManager::class.java)
      nm.createNotificationChannel(NotificationChannel("trips", "Trips", NotificationManager.IMPORTANCE_DEFAULT))
      nm.notify(1, Notification.Builder(context, "trips").setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("Trip reminder").setContentText("Italian vacation starts tomorrow").setAutoCancel(true)
        .setContentIntent(android.app.PendingIntent.getActivity(context, 0,
          android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("apksim://composeapp/trips")).setPackage(context.packageName),
          android.app.PendingIntent.FLAG_IMMUTABLE)).build())
    }) {
      FilledTonalButton({
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("trip", "Copied from ComposeApp"))
      }, Modifier.padding(start = 8.dp)) { Text("Copy") }
    }
    FeatureRow("Unlock", "biometrics: $unlock", {
      val prompt = android.hardware.biometrics.BiometricPrompt.Builder(context).setTitle("Unlock trips")
        .setNegativeButton("Cancel", context.mainExecutor) { _, _ -> unlock = "cancelled" }.build()
      prompt.authenticate(android.os.CancellationSignal(), context.mainExecutor,
        object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
          override fun onAuthenticationSucceeded(r: android.hardware.biometrics.BiometricPrompt.AuthenticationResult) { unlock = "unlocked" }
          override fun onAuthenticationFailed() { unlock = "not recognized" }
          override fun onAuthenticationError(code: Int, message: CharSequence) { unlock = "error: $message" }
        })
    })
    FeatureRow("Pick file", "file: $picked", { pickFile.launch("*/*") })
    FeatureRow("Open doc", "doc: $openedDoc", { openDoc.launch(arrayOf("*/*")) })
    FeatureRow("Choose trip", "trip: $trip", { chooseTrip.launch(android.content.Intent(context, TripChooserActivity::class.java)) })
    FeatureRow("Containers", null, { context.startActivity(android.content.Intent(context, ContainersActivity::class.java)) })
    FeatureRow("Share", null, {
      val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
        .putExtra(android.content.Intent.EXTRA_TEXT, "Italian vacation, June 3-17")
      context.startActivity(android.content.Intent.createChooser(send, "Share trip"))
    })
  }
}

/** Background work, the keystore and a service binding: each button records what happened beside it. */
@Composable
fun BackgroundAndKeys() {
  val context = LocalContext.current
  // Background work: a job, an exact alarm to a manifest receiver, a started service, work enqueued for a job. Each
  // records when it ran (scripts/job-check.sh).
  val prefs = context.getSharedPreferences("background", android.content.Context.MODE_PRIVATE)
  var ran by remember { mutableStateOf("") }
  var ended by remember { mutableStateOf("") }
  var replaced by remember { mutableStateOf("") }
  LaunchedEffect(Unit) {
    while (true) {
      ended = listOf("stop", "held", "again", "late").joinToString(", ") { "$it " + (prefs.getString(it, null) ?: "-") }
      replaced = listOf("self", "running", "periodic", "held", "create", "thread").joinToString(", ") { "$it " + (prefs.getString(it, null) ?: "-") }
      ran = listOf("job", "alarm", "service").joinToString(", ") { "$it " + (if (prefs.getBoolean(it, false)) "ran" else "-") } +
        ", work " + (prefs.getString("work", null) ?: "-")
      kotlinx.coroutines.delay(300)
    }
  }
  var keystore by remember { mutableStateOf("-") }
  var binding by remember { mutableStateOf("-") }
  Section("Background and keys") {
    FeatureRow("Background", null, {
      prefs.edit().clear().apply()
      context.getSystemService(android.app.job.JobScheduler::class.java).schedule(
        android.app.job.JobInfo.Builder(7, android.content.ComponentName(context, TripSyncJob::class.java)).setMinimumLatency(1000).build())
      context.getSystemService(android.app.AlarmManager::class.java).setExact(android.app.AlarmManager.ELAPSED_REALTIME,
        android.os.SystemClock.elapsedRealtime() + 1500,
        android.app.PendingIntent.getBroadcast(context, 0, android.content.Intent(context, ReminderReceiver::class.java),
          android.app.PendingIntent.FLAG_IMMUTABLE))
      context.startService(android.content.Intent(context, UploadService::class.java))
      val work = android.app.job.JobInfo.Builder(3, android.content.ComponentName(context, TripWorkService::class.java)).setOverrideDeadline(0).build()
      val (alps, tokyo) = listOf("Alps", "Tokyo").map { android.app.job.JobWorkItem(android.content.Intent().putExtra("trip", it)) }
      for (item in listOf(alps, tokyo, tokyo)) {  // the same object twice is two pieces of work
        context.getSystemService(android.app.job.JobScheduler::class.java).enqueue(work, item)
      }
    })
    Text("background: $ran", Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    // Jobs that end with work about: one cancelled while it holds a piece (every other tap with cancelAll, and then with
    // nothing enqueued after it), and a JobService that is given more just after its jobFinished.
    FeatureRow("Ending jobs", null, {
      val all = !prefs.getBoolean("all", true)
      prefs.edit().clear().putBoolean("all", all).commit()
      val jobs = context.getSystemService(android.app.job.JobScheduler::class.java)
      jobs.enqueue(CancelledWorkService.job(context), tripWork("Alps").apply { intent.putExtra("all", all) })
      if (!all) jobs.enqueue(LateWorkJob.job(context), tripWork("Alps"))  // cancelAll would take it too
    })
    Text("ended: $ended", Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FeatureRow("Keystore", "keystore: $keystore", { keystore = runCatching { keystoreCheck() }.getOrElse { "failed: $it" } })
    // Binding a service whose onBind returns null: a device reports it with onNullBinding, then the unbind is clean.
    FeatureRow("Bind", "bind: $binding", {
      val connection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName, service: android.os.IBinder) {
          binding = "connected"
        }
        override fun onServiceDisconnected(name: android.content.ComponentName) {
          binding = "disconnected"
        }
        override fun onNullBinding(name: android.content.ComponentName) {
          binding = "null binding to ${name.shortClassName}"
          context.unbindService(this)
        }
      }
      binding = "binding"
      context.bindService(android.content.Intent(context, NullBindingService::class.java), connection, android.content.Context.BIND_AUTO_CREATE)
    })
    // Jobs scheduled again under their own id: as the run ends, while it is on, over a periodic job, and with work in hand.
    FeatureRow("Replacing jobs", null, {
      prefs.edit().clear().apply()
      val jobs = context.getSystemService(android.app.job.JobScheduler::class.java)
      jobs.schedule(ReplacedJob.job(context, 8, "self", "first"))
      jobs.schedule(ReplacedJob.job(context, 9, "running", "first"))
      jobs.schedule(ReplacedJob.job(context, 10, "periodic", "daily", periodic = true))
      jobs.enqueue(HeldWorkService.job(context, "first"), tripWork("Alps"))
      // Scheduled again while the first job's service is still in onCreate: that job never starts.
      for ((id, service, case) in listOf(Triple(12, RemadeJob::class.java, "create"), Triple(13, SlowRemadeJob::class.java, "thread"))) {
        ReplacedJob.atCreate[service] = { jobs.schedule(ReplacedJob.job(context, id, case, "second", service = service)) }
        jobs.schedule(ReplacedJob.job(context, id, case, "first", service = service))
      }
    })
    Text("replaced: $replaced", Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    RetryingJobs()
    FinishingJobs()
  }
}

/** A 3 s HEVC + AAC clip played by ExoPlayer into a TextureView: MediaCodec, AudioTrack and the audio clock together. */
@Composable
fun ClipPlayer() {
  val context = LocalContext.current
  var playing by remember { mutableStateOf(false) }
  var status by remember { mutableStateOf("-") }
  FeatureRow("Play clip", "clip: $status", { playing = true })
  if (!playing) return
  val player = remember { androidx.media3.exoplayer.ExoPlayer.Builder(context).build() }
  val texture = remember { android.view.TextureView(context) }
  DisposableEffect(Unit) {
    val started = System.nanoTime()
    player.setVideoTextureView(texture)
    player.addListener(object : androidx.media3.common.Player.Listener {
      override fun onPlaybackStateChanged(state: Int) {
        if (state != androidx.media3.common.Player.STATE_ENDED) return
        status = "ended at %.1f s after %.1f s, video %s, audio %s".format(player.currentPosition / 1000.0,
          (System.nanoTime() - started) / 1e9, player.videoFormat?.sampleMimeType, player.audioFormat?.sampleMimeType)
      }

      override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
        status = "error: ${error.errorCodeName}"
      }
    })
    player.setMediaItem(androidx.media3.common.MediaItem.fromUri("android.resource://${context.packageName}/${R.raw.clip}"))
    player.prepare()
    player.play()
    onDispose { player.release() }
  }
  androidx.compose.ui.viewinterop.AndroidView({ texture }, Modifier.padding(top = 8.dp).fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.large))
}

/** Returns a trip name to whoever started it for a result. */
class TripChooserActivity : androidx.activity.ComponentActivity() {
  override fun onCreate(savedInstanceState: android.os.Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      dev.apksim.composeapp.ui.theme.ComposeAppTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
          Column(Modifier.padding(24.dp)) {
            Text("Choose a trip", style = MaterialTheme.typography.headlineMediumEmphasized)
            listOf("Italian vacation", "Tokyo weekend", "Alps ski trip").forEach { t ->
              val height = ButtonDefaults.MediumContainerHeight
              FilledTonalButton({ setResult(RESULT_OK, android.content.Intent().putExtra("trip", t)); finish() },
                  modifier = Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(height), shapes = ButtonDefaults.shapesFor(height)) {
                Text(t, style = ButtonDefaults.textStyleFor(height))
              }
            }
          }
        }
      }
    }
  }
}

class TripSyncJob : android.app.job.JobService() {
  override fun onStartJob(p: android.app.job.JobParameters): Boolean {
    getSharedPreferences("background", MODE_PRIVATE).edit().putBoolean("job", true).apply()
    return false
  }
  override fun onStopJob(p: android.app.job.JobParameters) = false
}

/** A job's service that is no JobService: its binder is a JobServiceEngine's, as androidx.core's JobIntentService does it. */
class TripWorkService : android.app.Service() {
  private lateinit var engine: android.app.job.JobServiceEngine

  override fun onCreate() {
    engine = object : android.app.job.JobServiceEngine(this) {
      override fun onStartJob(p: android.app.job.JobParameters): Boolean {
        kotlin.concurrent.thread {
          while (true) {
            val taken = generateSequence { p.dequeueWork() }.toList()  // all there is, before any is completed
            if (taken.isEmpty()) break  // asking with none in hand ends the job
            for (work in taken) {
              val prefs = getSharedPreferences("background", MODE_PRIVATE)
              val before = prefs.getString("work", null)?.let { "$it + " } ?: ""
              prefs.edit().putString("work", "$before${work.intent.getStringExtra("trip")} ${work.deliveryCount}").apply()
              p.completeWork(work)
            }
          }
        }
        return true
      }
      override fun onStopJob(p: android.app.job.JobParameters) = true
    }
  }

  override fun onBind(i: android.content.Intent?): android.os.IBinder = engine.binder
}

private fun tripWork(trip: String) = android.app.job.JobWorkItem(android.content.Intent().putExtra("trip", trip))

private fun android.content.Context.record(key: String, value: String) {
  getSharedPreferences("background", android.content.Context.MODE_PRIVATE).edit().putString(key, value).apply()
}

/**
 * Its job is cancelled while it holds the first piece of work, and "Andes" enqueued under the same id. A device then calls
 * onStopJob, lets the stopped run complete what it held, and gives "Andes" to a run of its own.
 */
class CancelledWorkService : android.app.Service() {
  private lateinit var engine: android.app.job.JobServiceEngine
  private val stopped = java.util.concurrent.CountDownLatch(1)

  override fun onCreate() {
    engine = object : android.app.job.JobServiceEngine(this) {
      override fun onStartJob(p: android.app.job.JobParameters): Boolean {
        kotlin.concurrent.thread {
          val work = p.dequeueWork() ?: return@thread
          val trip = work.intent.getStringExtra("trip")
          if (trip == "Andes") {
            record("again", if (stopped.count == 1L) "Andes" else "Andes in the stopped run")
            p.completeWork(work)
            p.dequeueWork()
            return@thread
          }
          val jobs = getSystemService(android.app.job.JobScheduler::class.java)
          if (work.intent.getBooleanExtra("all", false)) {
            jobs.cancelAll()
          } else {
            jobs.cancel(JOB)
            jobs.enqueue(job(this@CancelledWorkService), tripWork("Andes"))
          }
          val told = stopped.await(3, java.util.concurrent.TimeUnit.SECONDS)
          val more = p.dequeueWork()?.intent?.getStringExtra("trip")
          record("stop", if (told) "told" else "not told")
          // Not caught by the app on a device, where nothing is thrown.
          record("held", runCatching { p.completeWork(work); "completed" }.getOrElse { it.javaClass.simpleName } + (more?.let { " and given $it" } ?: ""))
        }
        return true
      }

      override fun onStopJob(p: android.app.job.JobParameters): Boolean {
        stopped.countDown()
        return true  // no use: a cancelled job is not run again
      }
    }
  }

  override fun onBind(i: android.content.Intent?): android.os.IBinder = engine.binder

  companion object {
    private const val JOB = 4
    fun job(c: android.content.Context) =
      android.app.job.JobInfo.Builder(JOB, android.content.ComponentName(c, CancelledWorkService::class.java)).setOverrideDeadline(0).build()
  }
}

/** A JobService whose job is given "Tokyo" just after it said jobFinished for "Alps": that is for the job's next run. */
class LateWorkJob : android.app.job.JobService() {
  override fun onStartJob(p: android.app.job.JobParameters): Boolean {
    android.os.Handler(mainLooper).post {
      val work = p.dequeueWork() ?: return@post
      val trip = work.intent.getStringExtra("trip")!!
      val before = getSharedPreferences("background", MODE_PRIVATE).getString("late", null)?.let { "$it + " } ?: ""
      record("late", before + trip)
      p.completeWork(work)
      jobFinished(p, false)
      if (trip == "Alps") getSystemService(android.app.job.JobScheduler::class.java).enqueue(job(this), tripWork("Tokyo"))
    }
    return true
  }

  override fun onStopJob(p: android.app.job.JobParameters) = false

  companion object {
    fun job(c: android.content.Context) =
      android.app.job.JobInfo.Builder(5, android.content.ComponentName(c, LateWorkJob::class.java)).setOverrideDeadline(0).build()
  }
}

private fun android.content.Context.append(key: String, value: String) {
  val before = getSharedPreferences("background", android.content.Context.MODE_PRIVATE).getString(key, null)
  record(key, if (before == null) value else "$before $value")
}

/** Its extras say which case it is and which of the jobs of its id: each start and stop is recorded. */
open class ReplacedJob : android.app.job.JobService() {
  override fun onCreate() {
    super.onCreate()
    val replace = atCreate.remove(javaClass) ?: return
    if (this is SlowRemadeJob) kotlin.concurrent.thread { replace() }.join() else replace()
  }

  override fun onStartJob(p: android.app.job.JobParameters): Boolean {
    val case = p.extras.getString("case")!!
    val text = p.extras.getString("text")!!
    append(case, text)
    val jobs = getSystemService(android.app.job.JobScheduler::class.java)
    val next = job(this, p.jobId, case, "second")
    if (text == "second") return false
    when (case) {
      // Scheduled again as the run ends, before the system can have put the run away.
      "self" -> { jobFinished(p, false); jobs.schedule(next) }
      // Scheduled again while the run is on: it is stopped.
      "running" -> android.os.Handler(mainLooper).post { jobs.schedule(next) }
      // A one-off job in the place of a periodic one that has run: it does not wait out the period.
      "periodic" -> { android.os.Handler(mainLooper).postDelayed({ jobs.schedule(next) }, 500); return false }
    }
    return true
  }

  override fun onStopJob(p: android.app.job.JobParameters): Boolean {
    append(p.extras.getString("case")!!, "stop")
    return false
  }

  companion object {
    /** What the next onCreate of a service does, once. */
    val atCreate = mutableMapOf<Class<*>, () -> Unit>()

    fun job(c: android.content.Context, id: Int, case: String, text: String, periodic: Boolean = false,
            service: Class<*> = ReplacedJob::class.java): android.app.job.JobInfo {
      val extras = android.os.PersistableBundle().apply { putString("case", case); putString("text", text) }
      val job = android.app.job.JobInfo.Builder(id, android.content.ComponentName(c, service)).setExtras(extras)
      return (if (periodic) job.setPeriodic(24 * 3_600_000L) else job.setOverrideDeadline(0)).build()
    }
  }
}

/** ReplacedJob whose onCreate schedules the job that replaces the one being started. */
class RemadeJob : ReplacedJob()

/** The same from another thread, as onCreate still runs. */
class SlowRemadeJob : ReplacedJob()

/**
 * Its first run holds "Alps" while "Tokyo" is enqueued with a changed JobInfo: a device stops that run and gives both, "Alps"
 * first and as a second delivery, to the job that replaced it.
 */
class HeldWorkService : android.app.Service() {
  private lateinit var engine: android.app.job.JobServiceEngine

  override fun onCreate() {
    engine = object : android.app.job.JobServiceEngine(this) {
      override fun onStartJob(p: android.app.job.JobParameters): Boolean {
        val first = p.extras.getString("text") == "first"
        kotlin.concurrent.thread {
          while (true) {
            val work = p.dequeueWork() ?: break
            append("held", "${work.intent.getStringExtra("trip")} ${work.deliveryCount}")
            if (first) {
              getSystemService(android.app.job.JobScheduler::class.java).enqueue(job(this@HeldWorkService, "second"), tripWork("Tokyo"))
              break  // held, neither completed nor asked for more
            }
            p.completeWork(work)
          }
        }
        return true
      }

      override fun onStopJob(p: android.app.job.JobParameters): Boolean {
        append("held", "stop")
        return false
      }
    }
  }

  override fun onBind(i: android.content.Intent?): android.os.IBinder = engine.binder

  companion object {
    fun job(c: android.content.Context, text: String) =
      android.app.job.JobInfo.Builder(11, android.content.ComponentName(c, HeldWorkService::class.java))
        .setExtras(android.os.PersistableBundle().apply { putString("text", text) }).setOverrideDeadline(0).build()
  }
}

class ReminderReceiver : android.content.BroadcastReceiver() {
  override fun onReceive(c: android.content.Context, i: android.content.Intent) {
    c.getSharedPreferences("background", android.content.Context.MODE_PRIVATE).edit().putBoolean("alarm", true).apply()
  }
}

class UpdatedReceiver : android.content.BroadcastReceiver() {
  override fun onReceive(c: android.content.Context, i: android.content.Intent) {
    android.util.Log.i("UpdatedReceiver", "got ${i.action}")
  }
}

class UploadService : android.app.Service() {
  override fun onBind(i: android.content.Intent?) = null
  override fun onStartCommand(i: android.content.Intent?, flags: Int, id: Int): Int {
    getSharedPreferences("background", MODE_PRIVATE).edit().putBoolean("service", true).apply()
    stopSelf(id)
    return START_NOT_STICKY
  }
}

/** AES-GCM with a key that lives in AndroidKeyStore, and an EC signature: what apps sealing tokens do. */
fun keystoreCheck(): String {
  val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
  val existed = ks.containsAlias("trip_key")
  val key = (ks.getKey("trip_key", null) as? javax.crypto.SecretKey) ?: javax.crypto.KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
    init(android.security.keystore.KeyGenParameterSpec.Builder("trip_key",
      android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
      .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setKeySize(256).build())
  }.generateKey()
  val enc = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply { init(javax.crypto.Cipher.ENCRYPT_MODE, key) }
  val sealed = enc.doFinal("secret trip".toByteArray())
  val dec = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply {
    init(javax.crypto.Cipher.DECRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(128, enc.iv))
  }
  val back = String(dec.doFinal(sealed))
  if (!ks.containsAlias("sign_key")) {
    java.security.KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply {
      initialize(android.security.keystore.KeyGenParameterSpec.Builder("sign_key", android.security.keystore.KeyProperties.PURPOSE_SIGN)
        .setDigests("SHA-256").build())
    }.generateKeyPair()
  }
  val priv = ks.getKey("sign_key", null) as java.security.PrivateKey
  val sig = java.security.Signature.getInstance("SHA256withECDSA").apply { initSign(priv); update(sealed) }.sign()
  val ok = java.security.Signature.getInstance("SHA256withECDSA").apply { initVerify(ks.getCertificate("sign_key").publicKey); update(sealed) }.verify(sig)
  return "$back, signature ${if (ok) "verified" else "BAD"}, key ${if (existed) "existed" else "new"}"
}
