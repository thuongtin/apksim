package dev.apksim.processes;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Process;

/** A job of the default process's that runs in {@code :remote}: it says where, and ends a little later. */
public class RemoteJob extends JobService {
  static volatile String ran = "none", stopped = "none";
  private static final java.util.concurrent.atomic.AtomicInteger runs = new java.util.concurrent.atomic.AtomicInteger();

  /** With "holdcreate" there, waits here until the default process has cancelled the job and its stop had time to come. */
  @Override
  public void onCreate() {
    super.onCreate();
    if (!getFileStreamPath("holdcreate").delete()) return;
    try {
      getFileStreamPath("creating").createNewFile();
      for (int i = 0; i < 400 && !getFileStreamPath("cancelled").exists(); i++) android.os.SystemClock.sleep(25);
      android.os.SystemClock.sleep(1000);  // the stop is sent at the default process's next tick: nothing here tells of it
      getFileStreamPath("created").createNewFile();
    } catch (java.io.IOException e) {
      ran = e.toString();
    }
  }

  @Override
  public boolean onStartJob(JobParameters p) {
    String text = p.getExtras().getString("text");
    ran = App.getProcessName() + " " + text + " " + runs.incrementAndGet();
    if ("fails once".equals(text) && !getFileStreamPath("failed").exists()) {
      try {
        getFileStreamPath("failed").createNewFile();
      } catch (java.io.IOException e) {
        ran = e.toString();
      }
      throw new IllegalStateException("as asked");
    }
    if ("ends its process".equals(text)) {
      java.io.File before = getFileStreamPath("ended");
      try {
        if (before.createNewFile()) Process.killProcess(Process.myPid());
      } catch (java.io.IOException e) {
        ran = e.toString();
      }
      before.delete();
    }
    new Thread(() -> {
      if ("slow".equals(text)) android.os.SystemClock.sleep(1000);
      if ("holds".equals(text)) android.os.SystemClock.sleep(8000);
      boolean again = false;
      if ("again".equals(text)) {
        try {
          again = getFileStreamPath("again").createNewFile();  // the first run only
        } catch (java.io.IOException e) {
          ran = e.toString();
        }
      }
      jobFinished(p, again);
      if ("ends after".equals(text)) Process.killProcess(Process.myPid());
    }).start();
    return true;
  }

  @Override public boolean onStopJob(JobParameters p) {
    stopped = p.getExtras().getString("text");
    return false;
  }
}
