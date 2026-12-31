package dev.apksim.jobfixture;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.app.job.JobWorkItem;
import java.util.HashSet;
import java.util.Set;

public class Job extends JobService {
  private static final Set<Integer> retried = new HashSet<>();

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
    int id = p.getJobId();
    boolean again = (id == 35 || id == 54 || id == 55) && retried.add(id);
    again |= id == 42 || id == 53;
    jobFinished(p, again);
    return true;
  }

  @Override
  public boolean onStopJob(JobParameters p) {
    return false;
  }
}
