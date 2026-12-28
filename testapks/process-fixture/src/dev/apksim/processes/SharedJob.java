package dev.apksim.processes;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.app.job.JobWorkItem;

/** A job of a process of its own, scheduled both by the default process and by {@code :remote}. */
public class SharedJob extends JobService {
  static volatile String ran = "none";
  /** Open once both schedulers' runs are on, so that the two numbers are held here at the same time. */
  private static final java.util.concurrent.CountDownLatch both = new java.util.concurrent.CountDownLatch(2);

  @Override
  public boolean onStartJob(JobParameters p) {
    if (p.getExtras().getBoolean("work")) {
      for (JobWorkItem w; (w = p.dequeueWork()) != null; p.completeWork(w)) {
        ran = App.getProcessName() + " " + w.getIntent().getStringExtra("w");
      }
      return true;
    }
    both.countDown();
    new Thread(() -> {
      try {
        both.await(30, java.util.concurrent.TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        return;
      }
      jobFinished(p, false);
    }).start();
    return true;
  }

  @Override public boolean onStopJob(JobParameters p) { return false; }

  static void schedule(android.content.Context c, int id, String work) {
    var extras = new android.os.PersistableBundle();
    extras.putBoolean("work", work != null);
    var jobs = c.getSystemService(android.app.job.JobScheduler.class);
    var job = new android.app.job.JobInfo.Builder(id, new android.content.ComponentName(c, SharedJob.class))
        .setExtras(extras).setMinimumLatency(1).build();
    if (work == null) jobs.schedule(job);
    else jobs.enqueue(job, new JobWorkItem(new android.content.Intent().putExtra("w", work)));
  }
}
