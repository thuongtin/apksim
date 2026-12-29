package dev.apksim.jobfixture;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.app.job.JobWorkItem;

public class GoneJob extends JobService {
  @Override
  public boolean onStartJob(JobParameters p) {
    StringBuilder work = new StringBuilder();
    for (JobWorkItem w = p.dequeueWork(); w != null; w = p.dequeueWork()) {
      work.append(' ').append(w.getExtras().getString("city")).append('*').append(w.getDeliveryCount());
      p.completeWork(w);
    }
    App.say("run " + p.getJobId() + (p.getExtras().isEmpty() ? "" : " extras=" + App.extras(p.getExtras())) + work);
    jobFinished(p, false);
    return true;
  }

  @Override
  public boolean onStopJob(JobParameters p) {
    return false;
  }
}
