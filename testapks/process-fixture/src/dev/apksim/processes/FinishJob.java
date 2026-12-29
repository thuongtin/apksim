package dev.apksim.processes;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;

/**
 * Jobs of {@code :remote} that call jobFinished inside onStartJob, ids 200 to 215: what each does is in its number's
 * bits, so MainActivity knows which stay to be run again.
 */
public class FinishJob extends JobService {
  static final int BASE = 200, ONGOING = 1, AGAIN = 2, THREAD = 4, ENGINE = 8;

  interface Finish { void jobFinished(boolean again); }

  static boolean start(Context c, int id, Finish finish) {
    int bits = id - BASE;
    try {
      c.getFileStreamPath("ran" + id).createNewFile();
      if ((bits & THREAD) == 0) {
        finish.jobFinished((bits & AGAIN) != 0);
      } else {
        Thread t = new Thread(() -> finish.jobFinished((bits & AGAIN) != 0));
        t.start();
        t.join();
      }
    } catch (java.io.IOException | InterruptedException e) {
      throw new IllegalStateException(e);
    }
    return (bits & ONGOING) != 0;
  }

  @Override public boolean onStartJob(JobParameters p) {
    return start(this, p.getJobId(), again -> jobFinished(p, again));
  }

  @Override public boolean onStopJob(JobParameters p) { return false; }
}
