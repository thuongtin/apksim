package dev.apksim.processes;

import android.app.Service;
import android.app.job.JobParameters;
import android.app.job.JobServiceEngine;
import android.content.Intent;
import android.os.IBinder;

/** As {@link FinishJob}, through a JobServiceEngine. */
public class FinishEngine extends Service {
  private JobServiceEngine engine;

  @Override public void onCreate() {
    engine = new JobServiceEngine(this) {
      @Override public boolean onStartJob(JobParameters p) {
        return FinishJob.start(FinishEngine.this, p.getJobId(), again -> jobFinished(p, again));
      }

      @Override public boolean onStopJob(JobParameters p) { return false; }
    };
  }

  @Override public IBinder onBind(Intent i) { return engine.getBinder(); }
}
