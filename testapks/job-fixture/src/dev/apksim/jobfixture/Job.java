package dev.apksim.jobfixture;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.app.job.JobWorkItem;

public class Job extends JobService {
  private static boolean retried;

  @Override
  public boolean onStartJob(JobParameters p) {
    StringBuilder work = new StringBuilder();
    // Only the jobs that had work enqueued: with none, dequeueWork ends the job, and jobFinished counts for nothing.
    for (JobWorkItem w = p.getJobId() < 30 ? p.dequeueWork() : null; w != null; w = p.dequeueWork()) {
      work.append(' ').append(w.getExtras().getString("city")).append('*').append(w.getDeliveryCount());
      p.completeWork(w);
    }
    App.say("run " + p.getJobId() + (p.getExtras().isEmpty() ? "" : " extras=" + App.extras(p.getExtras())) + work
        + (p.getJobId() < 30 ? "" : p.isOverrideDeadlineExpired() ? " expired" : " in time"));
    boolean again = p.getJobId() == 35 && !retried;
    retried |= again;
    again |= p.getJobId() == 42;
    jobFinished(p, again);
    return true;
  }

  @Override
  public boolean onStopJob(JobParameters p) {
    return false;
  }
}
