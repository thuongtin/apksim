package dev.apksim;

import android.app.JobSchedulerImpl;
import android.app.job.IJobCallback;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.app.job.JobWorkItem;
import android.os.Parcel;
import android.os.RemoteException;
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
import org.robolectric.shadows.ShadowJobService;

/**
 * JobSchedulerService's one list of the app's jobs, by namespace (JobScheduler.forNamespace): every context's scheduler
 * sees the same jobs, where Robolectric gives each scheduler object its own.
 *
 * <p>And its cap on an app's jobs. MAX_JOBS_PER_APP is 150, but the service compares the jobs already there with
 * {@code >} before it adds the new one, so an app gets 151; after that every schedule is refused, one that would
 * replace a job of the same id too. Work added to a job whose JobInfo is unchanged is not a new schedule.
 *
 * <p>And the work enqueued for each job, which Robolectric drops: {@link BackgroundWork} hands it to the running job
 * through JobParameters.dequeueWork. It stays with the job's id when the job is replaced, and goes when it is cancelled;
 * what the job's {@link Run} holds by then is that run's until it stops, so work enqueued under the id again is not mixed
 * with it.
 */
@Implements(className = "android.app.JobSchedulerImpl", isInAndroidSdk = false)
public class ShadowSimJobScheduler extends ShadowJobScheduler.ShadowJobSchedulerImpl {
  private static final int MAX_JOBS_PER_APP = 150;
  private static final Map<String, Map<Integer, JobInfo>> JOBS = new LinkedHashMap<>();  // guarded by itself; null: no namespace

  /** The work that waits for a job. Guarded by JOBS. */
  private static final class Work {
    final ArrayDeque<JobWorkItem> pending = new ArrayDeque<>();
    int nextId = 1;
  }

  /** One run of a job: by work id what it has taken and not completed. Guarded by JOBS. */
  static final class Run {
    private final int id;
    private final Map<Integer, JobWorkItem> executing = new HashMap<>();
    private boolean cancelled;  // the job was, while this run was on: work and a job of the same id since are not its own

    private Run(int id) {
      this.id = id;
    }
  }

  private record Key(String namespace, int id) {}

  private static final Map<Key, Work> WORK = new HashMap<>();
  private static final Map<Integer, Run> RUNS = new HashMap<>();  // by job id; guarded by JOBS

  @RealObject private JobSchedulerImpl real;

  /** Between tests (SimTestEnvironment.resetState). */
  static void reset() {
    synchronized (JOBS) {
      JOBS.clear();
      WORK.clear();
      cancelRuns();
    }
  }

  // The jobs BackgroundWork runs are those of no namespace.

  static Run startRun(int id) {
    synchronized (JOBS) {
      Run run = new Run(id);
      RUNS.put(id, run);
      return run;
    }
  }

  /** The run is over and its service gone: a cancel from now on is not about it. */
  static void endRun(Run run) {
    synchronized (JOBS) {
      RUNS.remove(run.id, run);
    }
  }

  private static void cancelRuns() {
    synchronized (JOBS) {
      for (Run run : RUNS.values()) run.cancelled = true;
      RUNS.clear();
    }
  }

  /** Whether the job was cancelled while this run of it was on. */
  static boolean isCancelled(Run run) {
    synchronized (JOBS) {
      return run.cancelled;
    }
  }

  /** The next piece of the job's work, now this run's to complete; null when none waits for it. */
  static JobWorkItem dequeueWork(Run run) {
    synchronized (JOBS) {
      Work w = run.cancelled ? null : WORK.get(new Key(null, run.id));
      JobWorkItem next = w == null ? null : w.pending.poll();
      if (next == null) return null;
      next.bumpDeliveryCount();
      run.executing.put(next.getWorkId(), next);
      return next;
    }
  }

  /**
   * Whether that piece of work was the run's to complete: with false JobParameters.completeWork throws. The service says
   * true to a run it has stopped (JobServiceContext.doCompleteWork), which cannot know that yet.
   */
  static boolean completeWork(Run run, int workId) {
    synchronized (JOBS) {
      return run.executing.remove(workId) != null || run.cancelled;
    }
  }

  /** Cancels the job this run did, unless work waits for it (with none able to come in between and be lost) or it is a new one. */
  static void cancelUnlessWorkWaits(JobScheduler scheduler, Run run) {
    synchronized (JOBS) {
      Work w = WORK.get(new Key(null, run.id));
      if (!run.cancelled && (w == null || w.pending.isEmpty())) scheduler.cancel(run.id);
    }
  }

  /** Whether the run has taken work it has not completed. */
  static boolean isWorking(Run run) {
    synchronized (JOBS) {
      return !run.executing.isEmpty();
    }
  }

  /** The job is done with its work, what waits too: work enqueued from here on is for its next run. */
  static void dropWork(Run run) {
    synchronized (JOBS) {
      run.executing.clear();
      if (!run.cancelled) WORK.remove(new Key(null, run.id));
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
      Run run = real.getNamespace() == null ? RUNS.remove(id) : null;
      if (run != null) run.cancelled = true;
    }
  }

  @Implementation
  @Override
  public void cancelAll() {
    super.cancelAll();
    synchronized (JOBS) {
      JOBS.remove(real.getNamespace());
      WORK.keySet().removeIf(k -> Objects.equals(k.namespace(), real.getNamespace()));
      if (real.getNamespace() == null) cancelRuns();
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

  /**
   * jobFinished also reaches the job's callback, as the real one does through JobServiceEngine: Robolectric's only notes
   * it, and noticed at a later tick it would take with it the work enqueued in between.
   */
  @Implements(JobService.class)
  public static class ShadowSimJobService extends ShadowJobService {
    @Implementation
    @Override
    protected void jobFinished(JobParameters params, boolean wantsReschedule) {
      super.jobFinished(params, wantsReschedule);
      IJobCallback callback = params == null ? null : params.getCallback();  // none in parameters a test made
      if (callback == null) return;
      try {
        callback.jobFinished(params.getJobId(), wantsReschedule);
      } catch (RemoteException e) {
        throw e.rethrowFromSystemServer();
      }
    }
  }
}
