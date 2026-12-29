package dev.apksim.composeapp

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private const val PREFS = "retry"
private val CASES = listOf("now", "space", "daily", "work", "cancel", "replace", "again", "once")

private fun Context.retryPrefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

/** One more run of CASE; how many there have been. */
@Synchronized
private fun Context.ran(case: String): Int {
  val n = retryPrefs().getInt(case, 0) + 1
  retryPrefs().edit().putInt(case, n).commit()
  return n
}

/**
 * Jobs and WorkManager workers that ask to run again (scripts/job-check.sh): the first run asks, the second is done.
 * Their backoff is an hour, so none runs again until `jobs run`.
 */
@Composable
fun RetryingJobs() {
  val context = LocalContext.current
  var runs by remember { mutableStateOf("") }
  LaunchedEffect(Unit) {
    while (true) {
      runs = CASES.joinToString(", ") { "$it " + context.retryPrefs().getInt(it, 0) } +
        ", held " + (context.retryPrefs().getString("held", null) ?: "-")
      kotlinx.coroutines.delay(300)
    }
  }
  FeatureRow("Retrying jobs", null, {
    context.retryPrefs().edit().clear().commit()
    val jobs = context.getSystemService(android.app.job.JobScheduler::class.java)
    jobs.schedule(RetryJob.job(context, 20, "now"))
    jobs.forNamespace("retry").schedule(RetryJob.job(context, 21, "space"))
    jobs.schedule(RetryJob.job(context, 22, "daily", periodic = true))
    jobs.enqueue(RetryWorkService.job(context), android.app.job.JobWorkItem(android.content.Intent().putExtra("trip", "Alps")))
    jobs.schedule(RetryJob.job(context, 24, "cancel"))
    jobs.schedule(RetryJob.job(context, 25, "replace"))
    val manager = androidx.work.WorkManager.getInstance(context)
    for (case in listOf("again", "once")) {
      manager.enqueue(androidx.work.OneTimeWorkRequestBuilder<RetryWorker>()
        .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 1, java.util.concurrent.TimeUnit.HOURS)
        .setInputData(androidx.work.Data.Builder().putString("case", case).build()).build())
    }
  })
  Text("retried: $runs", Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** `again` asks for a retry the first time it runs; `once` succeeds at once. */
class RetryWorker(context: Context, params: androidx.work.WorkerParameters) : androidx.work.Worker(context, params) {
  override fun doWork(): Result {
    val case = inputData.getString("case")!!
    return if (applicationContext.ran(case) == 1 && case == "again") Result.retry() else Result.success()
  }
}

/** A JobService whose first run asks to be run again, each case in its own way. */
class RetryJob : android.app.job.JobService() {
  override fun onStartJob(p: android.app.job.JobParameters): Boolean {
    val case = p.extras.getString("case")!!
    val first = ran(case) == 1
    val jobs = getSystemService(android.app.job.JobScheduler::class.java)
    when {
      // As onStartJob still runs.
      case == "space" -> jobFinished(p, first)
      // Cancelled, then asked for again: the cancel stands.
      case == "cancel" -> { jobs.cancel(p.jobId); jobFinished(p, first) }
      // A new job under the id, then the old run asks: the new one does not wait for the old one's backoff.
      case == "replace" && first -> { jobs.schedule(job(this, p.jobId, case)); jobFinished(p, true) }
      else -> kotlin.concurrent.thread { jobFinished(p, first) }
    }
    return true
  }

  override fun onStopJob(p: android.app.job.JobParameters) = false

  companion object {
    fun job(c: Context, id: Int, case: String, periodic: Boolean = false): android.app.job.JobInfo {
      val job = android.app.job.JobInfo.Builder(id, android.content.ComponentName(c, RetryJob::class.java))
        .setExtras(android.os.PersistableBundle().apply { putString("case", case) })
        .setBackoffCriteria(3_600_000L, android.app.job.JobInfo.BACKOFF_POLICY_LINEAR)
      return (if (periodic) job.setPeriodic(24 * 3_600_000L) else job.setOverrideDeadline(0)).build()
    }
  }
}

/** Its first run takes a piece of work and asks to be run again without completing it: a device gives it out once more. */
class RetryWorkService : android.app.Service() {
  private lateinit var engine: android.app.job.JobServiceEngine

  override fun onCreate() {
    engine = object : android.app.job.JobServiceEngine(this) {
      override fun onStartJob(p: android.app.job.JobParameters): Boolean {
        val first = ran("work") == 1
        val engine = this
        kotlin.concurrent.thread {
          while (true) {
            val work = p.dequeueWork() ?: break
            val held = "${work.intent.getStringExtra("trip")} ${work.deliveryCount}"
            val before = retryPrefs().getString("held", null)?.let { "$it + " } ?: ""
            retryPrefs().edit().putString("held", before + held).commit()
            if (first) {
              engine.jobFinished(p, true)
              break
            }
            p.completeWork(work)
          }
        }
        return true
      }

      override fun onStopJob(p: android.app.job.JobParameters) = false
    }
  }

  override fun onBind(i: android.content.Intent?): android.os.IBinder = engine.binder

  companion object {
    fun job(c: Context) = android.app.job.JobInfo.Builder(23, android.content.ComponentName(c, RetryWorkService::class.java))
      .setBackoffCriteria(3_600_000L, android.app.job.JobInfo.BACKOFF_POLICY_LINEAR).setOverrideDeadline(0).build()
  }
}
