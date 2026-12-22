package dev.apksim;

import android.app.JobSchedulerImpl;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.app.job.JobWorkItem;
import android.os.Parcel;
import android.util.ArrayMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowJobScheduler;

/**
 * JobSchedulerService's one list of the app's jobs, by namespace (JobScheduler.forNamespace): every context's scheduler
 * sees the same jobs, where Robolectric gives each scheduler object its own.
 *
 * <p>And its cap on an app's jobs. MAX_JOBS_PER_APP is 150, but the service compares the jobs already there with
 * {@code >} before it adds the new one, so an app gets 151; after that every schedule is refused, one that would
 * replace a job of the same id too. Work added to a job whose JobInfo is unchanged is not a new schedule.
 *
 * <p>And the work enqueued for each job, which Robolectric drops: {@link BackgroundWork} hands it to the running job
 * through JobParameters.dequeueWork. It stays with the job's id when the job is replaced, and goes when it is cancelled.
 */
@Implements(className = "android.app.JobSchedulerImpl", isInAndroidSdk = false)
public class ShadowSimJobScheduler extends ShadowJobScheduler.ShadowJobSchedulerImpl {
  private static final int MAX_JOBS_PER_APP = 150;
  private static final Map<String, Map<Integer, JobInfo>> JOBS = new LinkedHashMap<>();  // guarded by itself; null: no namespace

  /** A job's work: waiting, and by work id what the job has taken and not completed. Guarded by JOBS. */
  private static final class Work {
    final ArrayDeque<JobWorkItem> pending = new ArrayDeque<>();
    final Map<Integer, JobWorkItem> executing = new HashMap<>();
    int nextId = 1;
  }

  private record Key(String namespace, int id) {}

  private static final Map<Key, Work> WORK = new HashMap<>();

  @RealObject private JobSchedulerImpl real;

  /** Between tests (SimTestEnvironment.resetState). */
  static void reset() {
    synchronized (JOBS) {
      JOBS.clear();
      WORK.clear();
    }
  }

  // The jobs BackgroundWork runs are those of no namespace.

  /** The next piece of the job's work, now the job's to complete; null when none waits. */
  static JobWorkItem dequeueWork(int id) {
    synchronized (JOBS) {
      Work w = WORK.get(new Key(null, id));
      JobWorkItem next = w == null ? null : w.pending.poll();
      if (next == null) return null;
      next.bumpDeliveryCount();
      w.executing.put(next.getWorkId(), next);
      return next;
    }
  }

  /** Whether that piece of work was the job's to complete. */
  static boolean completeWork(int id, int workId) {
    synchronized (JOBS) {
      Work w = WORK.get(new Key(null, id));
      return w != null && w.executing.remove(workId) != null;
    }
  }

  /** Cancels the job unless work waits for it, with no work able to come in between and be lost. */
  static void cancelUnlessWorkWaits(JobScheduler scheduler, int id) {
    synchronized (JOBS) {
      Work w = WORK.get(new Key(null, id));
      if (w == null || w.pending.isEmpty()) scheduler.cancel(id);
    }
  }

  /** Whether the job has taken work it has not completed. */
  static boolean isWorking(int id) {
    synchronized (JOBS) {
      Work w = WORK.get(new Key(null, id));
      return w != null && !w.executing.isEmpty();
    }
  }

  static void dropWork(int id) {
    synchronized (JOBS) {
      WORK.remove(new Key(null, id));
    }
  }

  @Implementation
  @Override
  public int schedule(JobInfo job) {
    synchronized (JOBS) {
      int count = 0;
      for (Map<Integer, JobInfo> m : JOBS.values()) count += m.size();
      if (SystemLimits.ON && count > MAX_JOBS_PER_APP) {
        throw new IllegalStateException("Apps may not schedule more than " + MAX_JOBS_PER_APP + " distinct jobs");
      }
    }
    return add(job);
  }

  /** Robolectric's answer (a test can make jobs fail), and the job in the shared list if it was taken. */
  private int add(JobInfo job) {
    int result = super.schedule(job);
    if (result == JobScheduler.RESULT_SUCCESS) {
      synchronized (JOBS) {
        JOBS.computeIfAbsent(real.getNamespace(), n -> new LinkedHashMap<>()).put(job.getId(), job);
      }
    }
    return result;
  }

  @Implementation
  @Override
  public int enqueue(JobInfo job, JobWorkItem work) {
    synchronized (JOBS) {  // so that the job does not start before its work is there
      JobInfo same = getPendingJob(job.getId());
      int result = job.equals(same) ? add(job) : schedule(job);
      if (result == JobScheduler.RESULT_SUCCESS && work != null) {
        Work w = WORK.computeIfAbsent(new Key(real.getNamespace(), job.getId()), k -> new Work());
        JobWorkItem queued = copy(work);
        queued.setWorkId(w.nextId++);
        w.pending.add(queued);
      }
      return result;
    }
  }

  /** What the service would receive: the caller may enqueue the same object again, or change it. */
  private static JobWorkItem copy(JobWorkItem work) {
    Parcel p = Parcel.obtain();
    try {
      work.writeToParcel(p, 0);
      p.setDataPosition(0);
      return JobWorkItem.CREATOR.createFromParcel(p);
    } finally {
      p.recycle();
    }
  }

  @Implementation
  @Override
  public void cancel(int id) {
    super.cancel(id);
    synchronized (JOBS) {
      Map<Integer, JobInfo> mine = JOBS.get(real.getNamespace());
      if (mine != null && mine.remove(id) != null && mine.isEmpty()) JOBS.remove(real.getNamespace());
      WORK.remove(new Key(real.getNamespace(), id));
    }
  }

  @Implementation
  @Override
  public void cancelAll() {
    super.cancelAll();
    synchronized (JOBS) {
      JOBS.remove(real.getNamespace());
      WORK.keySet().removeIf(k -> Objects.equals(k.namespace(), real.getNamespace()));
    }
  }

  @Implementation
  protected void cancelInAllNamespaces() {
    super.cancelAll();
    reset();
  }

  @Implementation
  @Override
  public List<JobInfo> getAllPendingJobs() {
    synchronized (JOBS) {
      Map<Integer, JobInfo> mine = JOBS.get(real.getNamespace());
      return mine == null ? new ArrayList<>() : new ArrayList<>(mine.values());
    }
  }

  @Implementation
  protected Map<String, List<JobInfo>> getPendingJobsInAllNamespaces() {
    Map<String, List<JobInfo>> all = new ArrayMap<>();
    synchronized (JOBS) {
      JOBS.forEach((namespace, jobs) -> all.put(namespace, new ArrayList<>(jobs.values())));
    }
    return all;
  }

  @Implementation
  @Override
  public JobInfo getPendingJob(int id) {
    synchronized (JOBS) {
      Map<Integer, JobInfo> mine = JOBS.get(real.getNamespace());
      return mine == null ? null : mine.get(id);
    }
  }
}
