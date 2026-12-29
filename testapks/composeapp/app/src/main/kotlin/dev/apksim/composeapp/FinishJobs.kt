package dev.apksim.composeapp

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobWorkItem
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private const val PREFS = "finishing"

/*
 * jobFinished called in onStartJob, every way round (scripts/job-check.sh). A job's id is BASE plus these bits.
 */
private const val BASE = 100
private const val ENGINE = 16  // a JobServiceEngine's service, not a JobService
private const val AGAIN = 8  // jobFinished(true)
private const val ONGOING = 4  // onStartJob returns true
private const val THREAD = 2  // jobFinished from another thread
private const val WORK = 1  // the job holds a piece of work
private const val DEQUEUE_AFTER = 132  // dequeueWork after jobFinished
private const val ENQUEUE_AFTER = 133  // work enqueued after jobFinished, onStartJob true
private const val ENQUEUE_AFTER_DONE = 134  // the same, onStartJob false

private fun Context.finishing() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

@Synchronized
private fun Context.note(key: String, value: String) {
  val before = finishing().getString(key, null)?.split(", ") ?: emptyList()
  finishing().edit().putString(key, (before + value).sorted().joinToString(", ")).commit()
}

private fun finishJob(c: Context, id: Int): JobInfo {
  val engine = id < DEQUEUE_AFTER && (id - BASE) and ENGINE != 0
  val service = if (engine) FinishWorkService::class.java else FinishJob::class.java
  return JobInfo.Builder(id, ComponentName(c, service)).setOverrideDeadline(0)
    .setBackoffCriteria(3_600_000L, JobInfo.BACKOFF_POLICY_LINEAR).build()
}

private fun work(trip: String) = JobWorkItem(Intent().putExtra("trip", trip))

private fun Context.startFinishing(p: JobParameters, jobFinished: (Boolean) -> Unit): Boolean {
  val id = p.jobId
  val bits = id - BASE
  val first = !finishing().getBoolean("ran$id", false)
  finishing().edit().putBoolean("ran$id", true).commit()
  if (id == ENQUEUE_AFTER || id == ENQUEUE_AFTER_DONE) {
    val item = p.dequeueWork() ?: return false
    note("next", "$id ${item.intent.getStringExtra("trip")}")
    p.completeWork(item)
    jobFinished(false)
    if (first) getSystemService(JobScheduler::class.java).enqueue(finishJob(this, id), work("Tokyo"))
    return id == ENQUEUE_AFTER
  }
  if (id == DEQUEUE_AFTER) {
    jobFinished(false)
    val item = p.dequeueWork()
    note("after", item?.intent?.getStringExtra("trip") ?: "none")
    if (item != null) p.completeWork(item)
    return true
  }
  val item = if (bits and WORK != 0) p.dequeueWork() else null
  if (!first) {  // `jobs run` of a job that was kept
    if (item != null) {
      note("redelivered", "$id ${item.deliveryCount}")
      p.completeWork(item)
    }
    return false
  }
  note("first", "$id")
  val again = bits and AGAIN != 0
  if (bits and THREAD != 0) kotlin.concurrent.thread { jobFinished(again) }.join() else jobFinished(again)
  return bits and ONGOING != 0
}

class FinishJob : android.app.job.JobService() {
  override fun onStartJob(p: JobParameters) = startFinishing(p) { jobFinished(p, it) }
  override fun onStopJob(p: JobParameters) = false
}

class FinishWorkService : android.app.Service() {
  private lateinit var engine: android.app.job.JobServiceEngine

  override fun onCreate() {
    engine = object : android.app.job.JobServiceEngine(this) {
      override fun onStartJob(p: JobParameters): Boolean {
        val engine = this
        return startFinishing(p) { engine.jobFinished(p, it) }
      }

      override fun onStopJob(p: JobParameters) = false
    }
  }

  override fun onBind(i: Intent?): android.os.IBinder = engine.binder
}

@Composable
fun FinishingJobs() {
  val context = LocalContext.current
  var status by remember { mutableStateOf("") }
  LaunchedEffect(Unit) {
    while (true) {
      val p = context.finishing()
      status = "first " + (p.getString("first", null)?.split(", ")?.size ?: 0) +
        "; redelivered " + p.getString("redelivered", "-") + "; after " + p.getString("after", "-") +
        "; next " + p.getString("next", "-")
      kotlinx.coroutines.delay(300)
    }
  }
  FeatureRow("Finishing jobs", null, {
    context.finishing().edit().clear().commit()
    val jobs = context.getSystemService(JobScheduler::class.java)
    for (id in BASE until DEQUEUE_AFTER) {
      if ((id - BASE) and WORK != 0) jobs.enqueue(finishJob(context, id), work("Alps"))
      else jobs.schedule(finishJob(context, id))
    }
    for (id in listOf(DEQUEUE_AFTER, ENQUEUE_AFTER, ENQUEUE_AFTER_DONE)) jobs.enqueue(finishJob(context, id), work("Alps"))
  })
  Text("finishing: $status", Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
