package dev.apksim.jobfixture;

import android.app.Application;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.app.job.JobWorkItem;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.os.PersistableBundle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What scripts/job-persist-check.sh reads: the jobs pending as onCreate sees them, then, with the environment variable
 * JOBS (--env JOBS=...), what it schedules.
 */
public class App extends Application {
  @Override
  public void onCreate() {
    super.onCreate();
    String mode = System.getenv("JOBS");
    if ("quiet".equals(mode)) return;  // a launch that never asks for the JobScheduler
    JobScheduler jobs = getSystemService(JobScheduler.class);
    say("pending " + describe(jobs, jobs.getAllPendingJobs()));
    say("pending in ns " + describe(jobs.forNamespace("ns"), jobs.forNamespace("ns").getAllPendingJobs()));
    if ("schedule".equals(mode)) schedule(jobs);
    if ("deadline".equals(mode)) deadlines(jobs);
    if ("huge".equals(mode)) huge(jobs);
    if ("noboot".equals(mode)) {
      refused("no permission", () -> jobs.schedule(job(1).setPersisted(true).setMinimumLatency(3_600_000).build()));
    }
  }

  private void schedule(JobScheduler jobs) {
    PersistableBundle extras = new PersistableBundle();
    extras.putString("city", "Alps \u00fc\n<&>");
    extras.putInt("n", 7);
    extras.putLongArray("longs", new long[] {1, 2});
    PersistableBundle nested = new PersistableBundle();
    nested.putBoolean("yes", true);
    extras.putPersistableBundle("nested", nested);

    jobs.schedule(job(1).setPersisted(true).setMinimumLatency(3_600_000).setOverrideDeadline(7_200_000)
        .setBackoffCriteria(40_000, JobInfo.BACKOFF_POLICY_LINEAR).setExtras(extras).build());
    jobs.schedule(job(2).setPersisted(true).setPeriodic(3_600_000, 600_000).build());
    jobs.schedule(job(3).setMinimumLatency(3_600_000).build());
    jobs.forNamespace("ns").schedule(job(4).setPersisted(true).setRequiresCharging(true).setRequiresBatteryNotLow(true)
        .setRequiresStorageNotLow(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).build());
    JobInfo work = job(5).setPersisted(true).setMinimumLatency(3_600_000).build();
    for (String city : new String[] {"Andes", "Tokyo"}) {
      PersistableBundle piece = new PersistableBundle();
      piece.putString("city", city);
      jobs.enqueue(work, new JobWorkItem.Builder().setExtras(piece).build());
    }
    jobs.schedule(job(6).setPersisted(true).setMinimumLatency(3_600_000).build());
    jobs.cancel(6);
    jobs.schedule(job(7).setPersisted(true).setMinimumLatency(8_000).build());
    jobs.schedule(new JobInfo.Builder(8, new ComponentName(this, getPackageName() + ".GoneJob"))
        .setPersisted(true).setMinimumLatency(3_600_000).build());

    Bundle held = new Bundle();
    held.putString("k", "v");
    refused("transient", () -> jobs.schedule(job(20).setPersisted(true).setMinimumLatency(1).setTransientExtras(held).build()));
    refused("clip", () -> jobs.schedule(job(21).setPersisted(true).setMinimumLatency(1)
        .setClipData(ClipData.newPlainText("a", "b"), 0).build()));
    refused("trigger", () -> jobs.schedule(job(22).setPersisted(true)
        .addTriggerContentUri(new JobInfo.TriggerContentUri(Uri.parse("content://settings/system"), 0)).build()));
    refused("intent work", () -> jobs.enqueue(job(23).setPersisted(true).setMinimumLatency(3_600_000).build(),
        new JobWorkItem(new Intent("dev.apksim.jobfixture.WORK"))));
    say("scheduled");
  }

  /** Jobs with setOverrideDeadline: 30 to 32 and 35 run at it although what they ask for is not there. */
  private void deadlines(JobScheduler jobs) {
    jobs.schedule(job(30).setRequiresCharging(true).setOverrideDeadline(1_500).build());
    jobs.schedule(job(31).setMinimumLatency(3_600_000).setOverrideDeadline(1_500).build());
    jobs.schedule(job(32).setRequiresDeviceIdle(true).setOverrideDeadline(1_500).build());
    jobs.schedule(job(33).setOverrideDeadline(3_600_000).build());
    jobs.schedule(job(34).setRequiresCharging(true).build());
    // Asks to run again: after its backoff it has no deadline, so charging holds it once more.
    jobs.schedule(job(35).setRequiresCharging(true).setOverrideDeadline(1_500)
        .setBackoffCriteria(10_000, JobInfo.BACKOFF_POLICY_LINEAR).build());
    jobs.schedule(job(36).setMinimumLatency(13_000).build());  // runs after 35's backoff is over
    jobs.schedule(job(37).setPersisted(true).setRequiresCharging(true).setOverrideDeadline(7_200_000).build());
    jobs.schedule(job(38).setPersisted(true).setRequiresCharging(true).setOverrideDeadline(36_000_000).build());
    // Times as large as a long holds: they stay in the future, they do not wrap round into the past.
    jobs.schedule(job(39).setOverrideDeadline(Long.MAX_VALUE).build());
    jobs.schedule(job(40).setMinimumLatency(Long.MAX_VALUE).setOverrideDeadline(1_500).build());
    jobs.schedule(job(41).setPeriodic(Long.MAX_VALUE).build());  // runs once: its next period never comes
    // Asks to run again every time: forced twice, its second backoff is twice the first, and still ahead.
    jobs.schedule(job(42).setBackoffCriteria(Long.MAX_VALUE, JobInfo.BACKOFF_POLICY_LINEAR).build());
    Uri changes = Uri.parse("content://settings/system/jobfixture");
    jobs.schedule(job(43).addTriggerContentUri(new JobInfo.TriggerContentUri(changes, 0))
        .setTriggerContentUpdateDelay(Long.MAX_VALUE).build());
    getContentResolver().notifyChange(changes, null);
    // Through a Parcel, as a job crosses to another process: no deadline stays none, and one of 0 stays one.
    jobs.schedule(parceled(job(44).setRequiresCharging(true).build()));
    jobs.schedule(parceled(job(45).setMinimumLatency(3_600_000).build()));
    jobs.schedule(parceled(job(46).addTriggerContentUri(
        new JobInfo.TriggerContentUri(Uri.parse("content://settings/system/jobfixture46"), 0)).build()));
    jobs.schedule(parceled(job(47).setRequiresCharging(true).setOverrideDeadline(0).build()));
    say("scheduled");
  }

  /** Times as large as a long holds, where apksim adds to them: saved to the file, and after a backoff. */
  private void huge(JobScheduler jobs) {
    jobs.schedule(job(50).setPersisted(true).setMinimumLatency(Long.MAX_VALUE).build());
    jobs.schedule(job(51).setPersisted(true).setMinimumLatency(Long.MAX_VALUE).setOverrideDeadline(Long.MAX_VALUE).build());
    jobs.schedule(job(52).setPersisted(true).setPeriodic(Long.MAX_VALUE, 600_000).build());
    // Asks to run again every time, as 42 does: its backoff is what the file has to keep.
    jobs.schedule(job(53).setPersisted(true).setBackoffCriteria(Long.MAX_VALUE, JobInfo.BACKOFF_POLICY_LINEAR).build());
    // Ask to run again once, after ten seconds: the backoff replaces the latency or the period.
    jobs.schedule(job(54).setMinimumLatency(Long.MAX_VALUE).setBackoffCriteria(10_000, JobInfo.BACKOFF_POLICY_LINEAR).build());
    jobs.schedule(job(55).setPeriodic(Long.MAX_VALUE).setBackoffCriteria(10_000, JobInfo.BACKOFF_POLICY_LINEAR).build());
    say("scheduled");
  }

  private static JobInfo parceled(JobInfo job) {
    Parcel p = Parcel.obtain();
    try {
      job.writeToParcel(p, 0);
      p.setDataPosition(0);
      return JobInfo.CREATOR.createFromParcel(p);
    } finally {
      p.recycle();
    }
  }

  private JobInfo.Builder job(int id) {
    return new JobInfo.Builder(id, new ComponentName(this, Job.class));
  }

  private static void refused(String what, Runnable schedule) {
    try {
      schedule.run();
      say(what + " was taken");
    } catch (IllegalArgumentException e) {
      say(what + " refused: " + e.getMessage());
    }
  }

  private static String describe(JobScheduler jobs, List<JobInfo> pending) {
    List<JobInfo> sorted = new ArrayList<>(pending);
    sorted.sort(Comparator.comparingInt(JobInfo::getId));
    StringBuilder out = new StringBuilder("[");
    for (JobInfo j : sorted) {
      out.append(' ').append(j.getId()).append(':').append(j.getService().getShortClassName());
      if (jobs.getPendingJob(j.getId()) == null) out.append(" (getPendingJob null)");
      if (j.isPersisted()) out.append(" persisted");
      if (j.isPeriodic()) out.append(" periodic=").append(j.getIntervalMillis() / 1000).append('/').append(j.getFlexMillis() / 1000);
      // Rounded to a quarter hour: what is left of the hour or two, by the wall clock.
      if (j.getMinLatencyMillis() > 60_000) out.append(" earliest=").append(Math.round(j.getMinLatencyMillis() / 900_000.0)).append('q');
      if (j.getMaxExecutionDelayMillis() > 60_000) out.append(" latest=").append(Math.round(j.getMaxExecutionDelayMillis() / 900_000.0)).append('q');
      if (j.getBackoffPolicy() == JobInfo.BACKOFF_POLICY_LINEAR) out.append(" backoff=linear/").append(j.getInitialBackoffMillis() / 1000);
      if (j.isRequireCharging()) out.append(" charging");
      if (j.isRequireBatteryNotLow()) out.append(" batteryNotLow");
      if (j.isRequireStorageNotLow()) out.append(" storageNotLow");
      if (j.getRequiredNetwork() != null) out.append(" network=").append(j.getNetworkType());
      if (!j.getExtras().isEmpty()) out.append(" extras=").append(extras(j.getExtras()));
    }
    return out.append(" ]").toString();
  }

  static String extras(PersistableBundle b) {
    PersistableBundle nested = b.getPersistableBundle("nested");
    long[] longs = b.getLongArray("longs");
    return (b.getString("city") + "," + b.getInt("n") + (longs == null ? "" : "," + longs.length)
        + (nested == null ? "" : "," + nested.getBoolean("yes"))).replace("\n", "\\n").replace("\u00fc", "u:");
  }

  static void say(String what) {
    System.out.println("jobfixture: " + what);
  }
}
