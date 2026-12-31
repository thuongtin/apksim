package dev.apksim;

import android.Manifest;
import android.app.JobSchedulerImpl;
import android.app.job.IJobCallback;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.app.job.JobWorkItem;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.ArrayMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowJobScheduler;
import org.robolectric.shadows.ShadowJobService;
import org.robolectric.util.ReflectionHelpers;

/**
 * JobSchedulerService's list of each package's jobs, scoped by {@code (packageName, namespace)}
 * ({@link JobScheduler#forNamespace}): every context of a package sees that package's jobs while keeping distinct
 * packages in shared-JVM desktop mode isolated, each with its own {@code null} default namespace and full named
 * namespace support.
 *
 * <p>And its cap on an app's jobs. MAX_JOBS_PER_APP is 150 per package, but the service compares the jobs already
 * there with {@code >} before it adds the new one, so an app gets 151; after that every schedule is refused, one that
 * would replace a job of the same id too. Work added to a job whose JobInfo is unchanged is not a new schedule.
 *
 * <p>And the work enqueued for each job, which Robolectric drops: {@link BackgroundWork} hands it to the running job
 * through JobParameters.dequeueWork. It goes when the job is cancelled; what the job's {@link Run} holds by then is that
 * run's until it stops, so work enqueued under the id again is not mixed with it.
 *
 * <p>And each job's override deadline, on the uptime clock as the service's (elapsed realtime, which setting the wall
 * clock does not move). A periodic job has none that counts, and a job that backed off has lost its own
 * (JobSchedulerService.getRescheduleJobForFailureLocked).
 *
 * <p>Scheduling a job's id again replaces the job, as the service does (cancelJobImplLocked, "job rescheduled by app"): a
 * run that is on is stopped, and its work, what it held first, is the new job's. Only work enqueued with an unchanged
 * JobInfo leaves the job and its run alone.
 */
@Implements(className = "android.app.JobSchedulerImpl", isInAndroidSdk = false)
public class ShadowSimJobScheduler extends ShadowJobScheduler.ShadowJobSchedulerImpl {
  private static final int MAX_JOBS_PER_APP = 150;

  record JobScope(String pkg, String namespace) {}

  /** {@code scheduling} is another number each time the id is scheduled. */
  record PendingJob(String pkg, String namespace, JobInfo job, long scheduling) {}

  private static final Map<JobScope, Map<Integer, JobInfo>> JOBS = new LinkedHashMap<>();  // guarded by itself

  /** The work that waits for a job. Guarded by JOBS. */
  private static final class Work {
    final ArrayDeque<JobWorkItem> pending = new ArrayDeque<>();
    int nextId = 1;
  }

  /** One run of a job: by work id what it has taken and not completed. Guarded by JOBS. */
  static final class Run {
    private final Key key;
    private final Map<Integer, JobWorkItem> executing = new HashMap<>();
    private boolean cancelled;  // or replaced, while this run was on: work and a job of the same id since are not its own

    private Run(Key key) {
      this.key = key;
    }
  }

  private record Key(JobScope scope, int id) {}

  private static final Map<Key, Work> WORK = new HashMap<>();
  private static final Map<Key, Run> RUNS = new HashMap<>();  // guarded by JOBS
  private static final Map<Key, Long> SCHEDULINGS = new HashMap<>();  // guarded by JOBS
  private static long schedulings;

  /** MAX_NUM_PERSISTED_JOB_WORK_ITEMS of AOSP 17. */
  private static final int MAX_PERSISTED_WORK = 100_000;

  /** The wall clock times a persisted job may first run in; 0 and Long.MAX_VALUE for none. Guarded by JOBS. */
  private record Window(long earliest, long latest) {}

  private static final Map<Key, Window> WINDOWS = new HashMap<>();
  /** A restored periodic job: not before this uptime does it first run. Guarded by JOBS. */
  private record Restored(JobInfo job, long notBefore) {}

  private static final Map<Key, Restored> RESTORED = new HashMap<>();
  /** The uptime a job's override deadline passes at. Guarded by JOBS. */
  private record Deadline(JobInfo job, long at) {}

  private static final Map<Key, Deadline> DEADLINES = new HashMap<>();
  private static volatile boolean restored;

  @RealObject private JobSchedulerImpl real;

  /** Between tests (SimTestEnvironment.resetState). */
  static void reset() {
    synchronized (JOBS) {
      JOBS.clear();
      WORK.clear();
      SCHEDULINGS.clear();
      WINDOWS.clear();
      RESTORED.clear();
      DEADLINES.clear();
      restored = false;
      cancelRuns(s -> true);
    }
  }

  static Run startRun(String pkg, String namespace, int id) {
    synchronized (JOBS) {
      Key key = new Key(new JobScope(pkg, namespace), id);
      Run run = new Run(key);
      RUNS.put(key, run);
      return run;
    }
  }

  /** The run is over and its service gone: a cancel from now on is not about it. */
  static void endRun(Run run) {
    synchronized (JOBS) {
      RUNS.remove(run.key, run);
    }
  }

  private static void cancelRuns(Predicate<JobScope> of) {
    synchronized (JOBS) {
      RUNS.values().removeIf(run -> {
        if (!of.test(run.key.scope())) return false;
        run.cancelled = true;
        return true;
      });
    }
  }

  static boolean hasWork(String pkg, String namespace, int id) {
    synchronized (JOBS) {
      Work w = WORK.get(new Key(new JobScope(pkg, namespace), id));
      return w != null && !w.pending.isEmpty();
    }
  }

  /** Whether the job was cancelled or replaced while this run of it was on. */
  static boolean isCancelled(Run run) {
    synchronized (JOBS) {
      return run.cancelled;
    }
  }

  /** The next piece of the job's work, now this run's to complete; null when none waits for it. */
  static JobWorkItem dequeueWork(Run run) {
    synchronized (JOBS) {
      Work w = run.cancelled ? null : WORK.get(run.key);
      JobWorkItem next = w == null ? null : w.pending.poll();
      if (next == null) return null;
      next.bumpDeliveryCount();
      run.executing.put(next.getWorkId(), next);
      PersistedJobs.changed();
      return next;
    }
  }

  /**
   * Whether that piece of work was the run's to complete: with false JobParameters.completeWork throws. The service says
   * true to a run it has stopped (JobServiceContext.doCompleteWork), which cannot know that yet.
   */
  static boolean completeWork(Run run, int workId) {
    synchronized (JOBS) {
      boolean held = run.executing.remove(workId) != null;
      if (held) PersistedJobs.changed();
      return held || run.cancelled;
    }
  }

  /** Under JOBS: the job of this id is another one now, so the run that is on is over and what it held waits again. */
  private static void replaced(Key key) {
    SCHEDULINGS.put(key, ++schedulings);
    Run run = RUNS.remove(key);
    if (run == null) return;
    run.cancelled = true;
    requeue(key, run);
  }

  /**
   * Cancels the job this run did, unless work waits for it (with none able to come in between and be lost) or it is a new
   * one. {@code primary} is the app's own scheduler when the job is in it, else null.
   */
  static void cancelUnlessWorkWaits(JobScheduler primary, Run run) {
    synchronized (JOBS) {
      Work w = WORK.get(run.key);
      if (run.cancelled || w != null && !w.pending.isEmpty()) return;
      if (primary != null) primary.cancel(run.key.id());
      cancel(run.key.scope().pkg(), run.key.scope().namespace(), run.key.id());
    }
  }

  /** Whether the run has taken work it has not completed. */
  static boolean isWorking(Run run) {
    synchronized (JOBS) {
      return !run.executing.isEmpty();
    }
  }

  /** The run is over and its job to be run again: what it held waits again, ahead of what came since. */
  static void requeueWork(Run run) {
    synchronized (JOBS) {
      if (!run.cancelled) requeue(run.key, run);
    }
  }

  /** Under JOBS. */
  private static void requeue(Key key, Run run) {
    if (run.executing.isEmpty()) return;  // and with work in hand there is a Work of this id
    Work w = WORK.get(key);
    run.executing.values().stream().sorted(Comparator.comparingInt(JobWorkItem::getWorkId).reversed()).forEach(w.pending::addFirst);
    run.executing.clear();
  }

  /** The id the next work enqueued for the run's job will get: a mark between the work there is and what comes. */
  static int nextWorkId(Run run) {
    synchronized (JOBS) {
      Work w = run.cancelled ? null : WORK.get(run.key);
      return w == null ? 1 : w.nextId;
    }
  }

  /** The job is done with its work, what waits too: work enqueued from here on is for its next run. */
  static void dropWork(Run run) {
    dropWork(run, Integer.MAX_VALUE);
  }

  /** The same for what was enqueued before {@code mark} ({@link #nextWorkId}): the rest is for its next run. */
  static void dropWork(Run run, int mark) {
    synchronized (JOBS) {
      run.executing.clear();
      PersistedJobs.changed();
      Work w = run.cancelled ? null : WORK.get(run.key);
      if (w == null) return;
      w.pending.removeIf(item -> item.getWorkId() < mark);
      if (w.pending.isEmpty()) WORK.remove(run.key);
    }
  }

  private String pkg() {
    Context ctx = ReflectionHelpers.getField(real, "mContext");
    if (ctx != null && ctx.getPackageName() != null) return ctx.getPackageName();
    return RuntimeEnvironment.getApplication().getPackageName();
  }

  private JobScope scope() {
    return new JobScope(pkg(), real.getNamespace());
  }

  @Implementation
  @Override
  public int schedule(JobInfo job) {
    String myPkg = pkg();
    if (job.isPersisted() && !holdsBootPermission(myPkg)) {
      throw new IllegalArgumentException("Requested job cannot be persisted without holding"
          + " android.permission.RECEIVE_BOOT_COMPLETED permission");
    }
    synchronized (JOBS) {
      int count = 0;
      for (Map.Entry<JobScope, Map<Integer, JobInfo>> e : JOBS.entrySet()) {
        if (myPkg.equals(e.getKey().pkg())) count += e.getValue().size();
      }
      if (SystemLimits.ON && count > MAX_JOBS_PER_APP) {
        throw new IllegalStateException("Apps may not schedule more than " + MAX_JOBS_PER_APP + " distinct jobs");
      }
    }
    return add(job);
  }

  private static boolean holdsBootPermission(String pkg) {
    try {
      String[] asked = RuntimeEnvironment.systemContext.getPackageManager()
          .getPackageInfo(pkg, PackageManager.GET_PERMISSIONS).requestedPermissions;
      return asked != null && Arrays.asList(asked).contains(Manifest.permission.RECEIVE_BOOT_COMPLETED);
    } catch (PackageManager.NameNotFoundException e) {
      return false;
    }
  }

  /** Robolectric's answer (a test can make jobs fail), and the job in the shared list if it was taken. */
  private int add(JobInfo job) {
    int result = super.schedule(job);
    if (result == JobScheduler.RESULT_SUCCESS) {
      JobScope s = scope();
      synchronized (JOBS) {
        JOBS.computeIfAbsent(s, k -> new LinkedHashMap<>()).put(job.getId(), job);
        Key key = new Key(s, job.getId());
        replaced(key);
        long now = SimClock.currentTimeMillis();
        if (job.isPeriodic()) {
          WINDOWS.put(key, window(job, now));
        } else {
          WINDOWS.put(key, new Window(job.hasEarlyConstraint() ? after(now, job.getMinLatencyMillis()) : 0,
              job.hasLateConstraint() ? after(now, job.getMaxExecutionDelayMillis()) : Long.MAX_VALUE));
        }
        if (!job.isPeriodic() && job.hasLateConstraint()) deadline(key, job, job.getMaxExecutionDelayMillis());
        else DEADLINES.remove(key);
        PersistedJobs.changed();
      }
    }
    return result;
  }

  @Implementation
  @Override
  public int enqueue(JobInfo job, JobWorkItem work) {
    if (work != null && job.isPersisted() && work.getIntent() != null) {
      throw new IllegalArgumentException("Cannot persist JobWorkItems with Intents");
    }
    synchronized (JOBS) {  // so that the job does not start before its work is there
      if (work != null && job.isPersisted() && SystemLimits.ON && workCount(new Key(scope(), job.getId())) >= MAX_PERSISTED_WORK) {
        throw new IllegalStateException("Apps may not persist more than " + MAX_PERSISTED_WORK + " JobWorkItems per job");
      }
      JobInfo same = getPendingJob(job.getId());
      int result = job.equals(same) ? super.schedule(job) : schedule(job);  // unchanged: the job stays, only work is added
      if (result == JobScheduler.RESULT_SUCCESS && work != null) {
        Work w = WORK.computeIfAbsent(new Key(scope(), job.getId()), k -> new Work());
        JobWorkItem queued = copy(work);
        queued.setWorkId(w.nextId++);
        w.pending.add(queued);
        PersistedJobs.changed();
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
    JobScope s = scope();
    cancel(s.pkg(), s.namespace(), id);
  }

  @Implementation
  @Override
  public void cancelAll() {
    super.cancelAll();
    JobScope s = scope();
    synchronized (JOBS) {
      JOBS.remove(s);
      WORK.keySet().removeIf(k -> k.scope().equals(s));
      DEADLINES.keySet().removeIf(k -> k.scope().equals(s));
      cancelRuns(s::equals);
      PersistedJobs.changed();
    }
  }

  @Implementation
  protected void cancelInAllNamespaces() {
    super.cancelAll();
    cancelForPackage(pkg());
  }

  @Implementation
  @Override
  public List<JobInfo> getAllPendingJobs() {
    JobScope s = scope();
    synchronized (JOBS) {
      Map<Integer, JobInfo> mine = JOBS.get(s);
      return mine == null ? new ArrayList<>() : new ArrayList<>(mine.values());
    }
  }

  @Implementation
  protected Map<String, List<JobInfo>> getPendingJobsInAllNamespaces() {
    String myPkg = pkg();
    Map<String, List<JobInfo>> all = new ArrayMap<>();
    synchronized (JOBS) {
      for (Map.Entry<JobScope, Map<Integer, JobInfo>> e : JOBS.entrySet()) {
        if (myPkg.equals(e.getKey().pkg())) {
          all.put(e.getKey().namespace(), new ArrayList<>(e.getValue().values()));
        }
      }
    }
    return all;
  }

  @Implementation
  @Override
  public JobInfo getPendingJob(int id) {
    JobScope s = scope();
    synchronized (JOBS) {
      Map<Integer, JobInfo> mine = JOBS.get(s);
      return mine == null ? null : mine.get(id);
    }
  }

  // ---------------------------------------------------------------- runtime / BackgroundWork helpers

  static List<PendingJob> allPendingJobs() {
    List<PendingJob> out = new ArrayList<>();
    synchronized (JOBS) {
      for (Map.Entry<JobScope, Map<Integer, JobInfo>> e : JOBS.entrySet()) {
        JobScope s = e.getKey();
        for (JobInfo j : e.getValue().values()) {
          out.add(new PendingJob(s.pkg(), s.namespace(), j, SCHEDULINGS.getOrDefault(new Key(s, j.getId()), 0L)));
        }
      }
    }
    return out;
  }

  static JobInfo getPendingJob(String pkg, String namespace, int id) {
    synchronized (JOBS) {
      Map<Integer, JobInfo> m = JOBS.get(new JobScope(pkg, namespace));
      return m == null ? null : m.get(id);
    }
  }

  /** The job, the work that waits for it, and a run of it that is on. */
  static void cancel(String pkg, String namespace, int id) {
    JobScope s = new JobScope(pkg, namespace);
    synchronized (JOBS) {
      Map<Integer, JobInfo> m = JOBS.get(s);
      if (m != null && m.remove(id) != null && m.isEmpty()) JOBS.remove(s);
      WORK.remove(new Key(s, id));
      DEADLINES.remove(new Key(s, id));
      Run run = RUNS.remove(new Key(s, id));
      if (run != null) run.cancelled = true;
      PersistedJobs.changed();
    }
  }

  static void cancelForPackage(String pkg) {
    if (pkg == null) return;
    synchronized (JOBS) {
      JOBS.keySet().removeIf(s -> pkg.equals(s.pkg()));
      WORK.keySet().removeIf(k -> pkg.equals(k.scope().pkg()));
      DEADLINES.keySet().removeIf(k -> pkg.equals(k.scope().pkg()));
      cancelRuns(s -> pkg.equals(s.pkg()));
      PersistedJobs.changed();
    }
  }

  // ---------------------------------------------------------------- persisted jobs

  /**
   * {@code start} plus {@code delay}, Long.MAX_VALUE where that is more than a long holds: an app's latency, deadline or
   * period may be Long.MAX_VALUE, and a time that wrapped round would be long past.
   */
  static long after(long start, long delay) {
    long end = start + delay;
    return delay > 0 && end < start ? Long.MAX_VALUE : end;
  }

  /** A periodic job's next run: in the last flex of a period from {@code now}. */
  private static Window window(JobInfo job, long now) {
    return new Window(after(now, job.getIntervalMillis() - job.getFlexMillis()), after(now, job.getIntervalMillis()));
  }

  /** Under JOBS. */
  private static int workCount(Key key) {
    Work w = WORK.get(key);
    Run run = RUNS.get(key);
    return (w == null ? 0 : w.pending.size()) + (run == null ? 0 : run.executing.size());
  }

  /** A run of a periodic job is over: the one after it is what a restart waits for. */
  static void periodDone(String pkg, String namespace, int id) {
    synchronized (JOBS) {
      JobInfo j = getPendingJob(pkg, namespace, id);
      if (j == null || !j.isPeriodic()) return;
      WINDOWS.put(new Key(new JobScope(pkg, namespace), id), window(j, SimClock.currentTimeMillis()));
      PersistedJobs.changed();
    }
  }

  /** The job waits {@code millis} to run again (its backoff), with no deadline any more. */
  static void backedOff(String pkg, String namespace, int id, long millis) {
    synchronized (JOBS) {
      Key key = new Key(new JobScope(pkg, namespace), id);
      WINDOWS.put(key, new Window(after(SimClock.currentTimeMillis(), millis), Long.MAX_VALUE));
      DEADLINES.remove(key);
      PersistedJobs.changed();
    }
  }

  /** Under JOBS: the job's deadline passes {@code millis} from now. */
  private static void deadline(Key key, JobInfo job, long millis) {
    DEADLINES.put(key, new Deadline(job, after(SystemClock.uptimeMillis(), millis)));
  }

  /** Whether the job's override deadline has passed: it then runs whatever its constraints and latency say. */
  static boolean deadlineExpired(String pkg, String namespace, JobInfo job) {
    synchronized (JOBS) {
      Deadline d = DEADLINES.get(new Key(new JobScope(pkg, namespace), job.getId()));
      return d != null && d.job() == job && SystemClock.uptimeMillis() >= d.at();
    }
  }

  /** Whether jobs came from the file: they run whether or not this run of the app asks for the JobScheduler. */
  static boolean restored() {
    return restored;
  }

  /** The uptime before which a restored periodic job does not run; 0 for any other job. */
  static long notBefore(String pkg, String namespace, JobInfo job) {
    synchronized (JOBS) {
      Restored r = RESTORED.get(new Key(new JobScope(pkg, namespace), job.getId()));
      return r != null && r.job() == job ? r.notBefore() : 0;
    }
  }

  static void restore(String pkg, List<PersistedJobs.Saved> saved) {
    synchronized (JOBS) {
      for (PersistedJobs.Saved s : saved) {
        JobScope scope = new JobScope(pkg, s.namespace());
        Key key = new Key(scope, s.job().getId());
        JOBS.computeIfAbsent(scope, k -> new LinkedHashMap<>()).put(key.id(), s.job());
        SCHEDULINGS.put(key, ++schedulings);
        WINDOWS.put(key, new Window(s.earliest(), s.latest()));
        if (s.job().isPeriodic()) {
          long wait = Math.max(s.earliest() - SimClock.currentTimeMillis(), 0);
          RESTORED.put(key, new Restored(s.job(), after(SystemClock.uptimeMillis(), wait)));
        } else if (s.latest() != Long.MAX_VALUE) {  // by the wall clock: one that passed while the app was closed is due
          deadline(key, s.job(), Math.max(s.latest() - SimClock.currentTimeMillis(), 0));
        }
        if (!s.work().isEmpty()) {
          Work w = new Work();
          for (JobWorkItem item : s.work()) {
            item.setWorkId(w.nextId++);
            w.pending.add(item);
          }
          WORK.put(key, w);
        }
        restored = true;
      }
    }
  }

  /** The package's persisted jobs, each with the work a run of it holds ahead of what waits. */
  static List<PersistedJobs.Saved> persisted(String pkg) {
    List<PersistedJobs.Saved> out = new ArrayList<>();
    synchronized (JOBS) {
      for (Map.Entry<JobScope, Map<Integer, JobInfo>> e : JOBS.entrySet()) {
        if (!e.getKey().pkg().equals(pkg)) continue;
        for (JobInfo j : e.getValue().values()) {
          if (!j.isPersisted()) continue;
          Key key = new Key(e.getKey(), j.getId());
          List<JobWorkItem> work = new ArrayList<>();
          Run run = RUNS.get(key);
          if (run != null) run.executing.values().stream().sorted(Comparator.comparingInt(JobWorkItem::getWorkId)).forEach(work::add);
          Work w = WORK.get(key);
          if (w != null) work.addAll(w.pending);
          work.removeIf(item -> item.getIntent() != null || item.getGrants() != null);
          Window window = WINDOWS.get(key);
          out.add(new PersistedJobs.Saved(e.getKey().namespace(), j, window.earliest(), window.latest(), work));
        }
      }
    }
    return out;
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
