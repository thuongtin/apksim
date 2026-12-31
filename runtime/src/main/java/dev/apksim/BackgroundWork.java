package dev.apksim;

import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.Notification;
import android.app.Service;
import android.app.job.IJobCallback;
import android.app.job.IJobService;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.app.job.JobWorkItem;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowAlarmManager;

/**
 * Work that runs outside activities, which Robolectric records and a device's system server would run: started
 * services (startService, startForegroundService), JobScheduler jobs (and so WorkManager's SystemJobService), and
 * alarms (on the elapsedRealtime clock Robolectric fires them itself once {@link #enableAlarms} is on, on the wall clock
 * TimeZones.ShadowSimAlarmManager does). Jobs run when their delay has passed; network and battery constraints count as
 * met, charging and idle ones wait for `jobs run [PKG] ID` or the job's override deadline.
 */
final class BackgroundWork {
  record JobKey(String pkg, String namespace, int id) {}

  private final Application app;
  private final Map<ComponentName, ServiceController<? extends Service>> services = new HashMap<>();  // started
  /** Those and the ones about to be, as startService and stopService left them, from any thread. */
  private final Set<ComponentName> asked = ConcurrentHashMap.newKeySet();
  /** How many starts of each have not run yet. */
  private final Map<ComponentName, Integer> queued = new ConcurrentHashMap<>();
  private final Map<JobKey, Long> firstSeen = new HashMap<>();  // job key -> uptime it was first seen
  private final Map<JobKey, Long> lastRun = new HashMap<>();
  /** Which scheduling of the job's id those and the failures are about. */
  private final Map<JobKey, Long> schedulings = new HashMap<>();
  private final Map<JobKey, RunningJob> runningJobs = new HashMap<>();
  /** Jobs of this process's scheduler that run in the process their service declares (--processes declared). */
  private final Map<JobKey, Away> runningAway = new HashMap<>();
  /** The reverse: by the run's number, another process's jobs that run here, and what to call once each has finished. */
  private final Map<Long, ForAnother> forOthers = Collections.synchronizedMap(new LinkedHashMap<>());
  private final Set<Long> startingForOthers = new HashSet<>(), stoppedEarly = new HashSet<>();  // main thread
  /** How often in a row JOB's process ended before the job did: another job with its id starts anew. */
  private record Failures(JobInfo job, int count) {}
  private final Map<JobKey, Failures> failures = new HashMap<>();
  private int startId;

  /** A run in another process: its place in this scheduler, and how to tell that process to stop it. */
  private static final class Away {
    final ShadowSimJobScheduler.Run run;
    Runnable stop;  // null once sent

    Away(ShadowSimJobScheduler.Run run) {
      this.run = run;
    }
  }

  private record ForAnother(RunningJob job, Consumer<Boolean> done) {}

  /** The other processes' runs that are on, in the order they came. */
  private List<Map.Entry<Long, ForAnother>> forOthersSnapshot() {
    synchronized (forOthers) {
      return List.copyOf(forOthers.entrySet().stream().map(e -> Map.entry(e.getKey(), e.getValue())).toList());
    }
  }

  private BackgroundWork(Application app) {
    this.app = app;
  }

  private static BackgroundWork current;

  static synchronized BackgroundWork of(Application app) {
    if (current == null || current.app != app) current = new BackgroundWork(app);
    return current;
  }

  /** Whether anything asked for it yet: a service was started, or a command read it. */
  static synchronized boolean used(Application app) {
    return current != null && current.app == app;
  }

  /** Before the app runs: Robolectric then fires alarms itself when the clock reaches them. */
  static void enableAlarms() {
    ShadowAlarmManager.setAutoSchedule(true);
  }

  private final Map<String, ServiceController<? extends Service>> bound = new HashMap<>();

  /**
   * Makes bindService(intent) connect to this app service, created now and kept: Robolectric connects a binding only
   * to a binder registered for it. In-process, the binder is the service's own object, as with a local service. (Not
   * the instance BoundServices keeps: an app that also starts its messaging service then has two.)
   */
  void bindable(Intent intent, ComponentName c) {
    if (bound.containsKey(c.getClassName())) return;
    try {
      Class<? extends Service> cls = Class.forName(c.getClassName(), true, app.getClassLoader()).asSubclass(Service.class);
      ServiceController<? extends Service> s = Robolectric.buildService(cls, intent).create();
      android.os.IBinder binder = s.get().onBind(intent);
      shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(intent, c, binder);
      bound.put(c.getClassName(), s);
    } catch (ReflectiveOperationException | RuntimeException e) {
      System.err.println("[apksim] cannot bind " + c.getShortClassName() + ": " + e);
    }
  }

  void tick() {
    if (!services.isEmpty()) BoundServices.of(app).inOrder(this::stoppedThemselves);
    if (DesktopIpc.active || LazySystemServices.isLoaded("jobscheduler") || ShadowSimJobScheduler.restored()) runJobs(null, -1);
    for (var e : forOthersSnapshot()) {
      if (e.getValue().job().finished && forOthers.remove(e.getKey(), e.getValue())) ended(e.getValue());
    }
  }

  /**
   * The app's startService and stopService, on the main looper after the call returns, as on a device, and so in the order
   * they were made with bindService and unbindService: startService then unbindService in one method keeps the service.
   */
  static void startService(Intent intent) {
    BackgroundWork w = of(RuntimeEnvironment.getApplication());
    Intent si = new Intent(intent);
    ComponentName c = w.resolve(si);
    if (c != null) {
      w.asked.add(c);
      w.queued.merge(c, 1, Integer::sum);
    }
    BoundServices.of(w.app).inOrder(() -> w.start(si));
  }

  /** Whether the service was started, which is what a device answers. */
  static boolean stopService(Intent intent) {
    BackgroundWork w = of(RuntimeEnvironment.getApplication());
    ComponentName c = w.resolve(intent);
    if (c == null) return false;
    boolean started = w.asked.remove(c);
    BoundServices.of(w.app).inOrder(() -> {
      if (w.services.remove(c) != null) w.stopped(c);
    });
    return started;
  }

  private ComponentName resolve(Intent si) {
    if (si.getComponent() != null) return si.getComponent();
    ResolveInfo r = app.getPackageManager().resolveService(si, 0);
    return r == null || r.serviceInfo == null ? null : new ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
  }

  private void start(Intent si) {
    shadowOf(app).getNextStartedService();  // Robolectric's record of it
    stoppedThemselves();
    ComponentName c = resolve(si);
    if (c == null) {
      System.err.println("[apksim] no service for " + si);
      return;
    }
    queued.computeIfPresent(c, (k, n) -> n > 1 ? n - 1 : null);
    if (!c.getPackageName().equals(app.getPackageName())) {
      asked.remove(c);
      System.err.println("[apksim] service outside the app, ignored: " + c.flattenToShortString());
      return;
    }
    try {
      Class<? extends Service> cls = Class.forName(c.getClassName(), true, app.getClassLoader()).asSubclass(Service.class);
      ServiceController<? extends Service> s = BoundServices.of(app).start(c, cls, si);
      if (services.put(c, s) == null) {
        System.err.println("[apksim] service started: " + c.getShortClassName());
      }
      BoundServices.of(app).connect(c);  // a binding without BIND_AUTO_CREATE was waiting for it
      s.withIntent(si).startCommand(0, ++startId);
    } catch (ReflectiveOperationException | RuntimeException e) {
      System.err.println("[apksim] service " + c.getShortClassName() + " failed to start: " + e);
      if (!services.containsKey(c)) asked.remove(c);
    }
  }

  private void stoppedThemselves() {
    for (ComponentName c : List.copyOf(services.keySet())) {
      if (!shadowOf(services.get(c).get()).isStoppedBySelf()) continue;
      services.remove(c);
      if (!queued.containsKey(c)) asked.remove(c);
      stopped(c);
    }
  }

  private void stopped(ComponentName c) {
    BoundServices.of(app).stopped(c);
    System.err.println("[apksim] service stopped: " + c.getClassName());
  }

  /** Stops and removes any running or tracked jobs belonging to {@code pkg} (crash/teardown). */
  static void cancelForPackage(String pkg) {
    if (pkg == null) return;
    BackgroundWork w;
    synchronized (BackgroundWork.class) {
      w = current;
    }
    if (w == null) return;
    List<JobKey> mine = new ArrayList<>();
    for (JobKey k : w.runningJobs.keySet()) {
      if (pkg.equals(k.pkg())) mine.add(k);
    }
    for (JobKey k : mine) {
      RunningJob job = w.runningJobs.remove(k);
      if (job == null) continue;
      try {
        job.stop();
        job.destroy();
      } catch (Throwable ignored) {
        // Best-effort cleanup on crash teardown.
      }
    }
    w.firstSeen.keySet().removeIf(k -> pkg.equals(k.pkg()));
    w.lastRun.keySet().removeIf(k -> pkg.equals(k.pkg()));
  }

  /** Runs due jobs across primary and registered desktop guests, or with forceId >= 0 that job immediately. */
  private String runJobs(String forcePkg, int forceId) {
    long now = SystemClock.uptimeMillis();
    String result = forceId >= 0
        ? Answers.failed(NO_JOB + (forcePkg != null ? forcePkg + " " : "") + forceId) : null;
    // Copies: a service made or destroyed runs what waits for the main looper, and that can be a job here (see runJob, endedAway).
    for (var e : new HashMap<>(runningJobs).entrySet()) {
      RunningJob job = e.getValue();
      if (ShadowSimJobScheduler.isCancelled(job.run)) job.stop();
      if (!job.finished || !runningJobs.remove(e.getKey(), job)) continue;
      finished(e.getKey(), job);
    }
    for (Away away : List.copyOf(runningAway.values())) {
      if (away.stop == null || !ShadowSimJobScheduler.isCancelled(away.run)) continue;
      away.stop.run();
      away.stop = null;
    }
    for (ShadowSimJobScheduler.PendingJob pj : ShadowSimJobScheduler.allPendingJobs()) {
      JobInfo j = pj.job();
      JobKey key = new JobKey(pj.pkg(), pj.namespace(), j.getId());
      // Over, or replaced, since the list was made.
      if (ShadowSimJobScheduler.getPendingJob(key.pkg(), key.namespace(), key.id()) != j) continue;
      if (runningJobs.containsKey(key) || runningAway.containsKey(key)) continue;
      // Scheduled again since: a new job, whose latency and period count from now.
      Long scheduling = schedulings.put(key, pj.scheduling());
      Failures failed = failures.get(key);
      if (scheduling != null && scheduling != pj.scheduling() || failed != null && failed.job() != j) {
        firstSeen.remove(key);
        lastRun.remove(key);
        failures.remove(key);
      }
      long seen = firstSeen.computeIfAbsent(key, k -> now);
      Long last = lastRun.get(key);
      // At its override deadline a job runs whatever it asked for (JobStatus.isReady); nothing here plays Doze, a
      // standby bucket's quota or a background restriction, which the deadline does not override.
      boolean expired = ShadowSimJobScheduler.deadlineExpired(key.pkg(), key.namespace(), j);
      boolean due = j.isPeriodic()
          ? last == null ? now >= ShadowSimJobScheduler.notBefore(key.pkg(), key.namespace(), j)
              : now >= ShadowSimJobScheduler.after(last, j.getIntervalMillis())
          : last == null && (expired || now >= ShadowSimJobScheduler.after(seen, j.getMinLatencyMillis()));
      boolean waits = !expired && (j.isRequireCharging() || j.isRequireDeviceIdle());
      boolean forced = forceId >= 0 && j.getId() == forceId && (forcePkg == null || forcePkg.equals(pj.pkg()));
      if (!forced && (!due || waits)) continue;
      String ran = runJob(key, j);
      if (forceId < 0 || forced) result = ran;  // not another job's that was due as well
    }
    return result;
  }

  private String runJob(JobKey key, JobInfo j) {
    boolean expired = ShadowSimJobScheduler.deadlineExpired(key.pkg(), key.namespace(), j);
    // Work enqueued for a job is held by this process's scheduler, so a job with work runs here.
    if (AppProcesses.on && !ShadowSimJobScheduler.hasWork(key.pkg(), key.namespace(), key.id())) {
      Away away = new Away(ShadowSimJobScheduler.startRun(key.pkg(), key.namespace(), key.id()));
      away.stop = AppProcesses.runJob(j, key.namespace(), expired, done -> endedAway(key, j, done));
      if (away.stop != null) {
        lastRun.put(key, SystemClock.uptimeMillis());
        runningAway.put(key, away);
        return "ran job " + j.getId();
      }
      ShadowSimJobScheduler.endRun(away.run);
    }
    // The run begins before its service: a job scheduled again under this id from here on, by onCreate or another thread
    // while that runs, takes this one's place.
    ShadowSimJobScheduler.Run run = ShadowSimJobScheduler.startRun(key.pkg(), key.namespace(), key.id());
    try {
      String primaryPkg = app.getPackageName();
      ServiceController<? extends Service> c;
      if (DesktopIpc.active && !key.pkg().equals(primaryPkg)) {
        c = DesktopServices.createService(key.pkg(), j.getService().getClassName(), null);
      } else {
        c = create(j);
      }
      RunningJob job = new RunningJob(key.pkg(), key.id(), c, run);
      // As a device with a job replaced before its service is bound: that one is neither started nor stopped.
      if (ShadowSimJobScheduler.isCancelled(run) || ShadowSimJobScheduler.getPendingJob(key.pkg(), key.namespace(), key.id()) != j) {
        job.destroy();
        return "ran job " + j.getId();
      }
      JobParameters p = parameters(j, key.namespace(), expired, job);
      lastRun.put(key, SystemClock.uptimeMillis());
      System.err.println("[apksim] job " + j.getId() + " runs in " + key.pkg() + "/" + j.getService().getShortClassName());
      runningJobs.put(key, job);
      job.start(j, p);
      if (job.finished) {
        runningJobs.remove(key);
        finished(key, job);
      }
      return "ran job " + j.getId();
    } catch (ReflectiveOperationException | RemoteException | RuntimeException e) {
      RunningJob job = runningJobs.remove(key);
      if (job != null) job.destroy();
      ShadowSimJobScheduler.endRun(run);
      System.err.println("[apksim] job " + j.getId() + " failed: " + e);
      return Answers.failed("job " + j.getId() + " failed: " + e);
    }
  }

  private ServiceController<? extends Service> create(JobInfo j) throws ReflectiveOperationException {
    Class<? extends Service> cls = Class.forName(j.getService().getClassName(), true, app.getClassLoader()).asSubclass(Service.class);
    return Robolectric.buildService(cls).create();
  }

  /** [namespace]: the one of the JobScheduler it was scheduled with (forNamespace), null for the default one. */
  private static JobParameters parameters(JobInfo j, String namespace, boolean expired, IBinder callback) {
    return new JobParameters(callback, namespace, j.getId(), j.getExtras(), j.getTransientExtras(), j.getClipData(), 0, expired,
        j.isExpedited(), j.isUserInitiated(), null, null, null);
  }

  /** A job of another process's scheduler whose service this one declares; DONE once it has finished, with false when it did not start. Main thread. */
  static void runForAnother(long number, JobInfo j, String namespace, boolean expired, Consumer<Boolean> done) {
    BackgroundWork w = of(RuntimeEnvironment.getApplication());
    RunningJob job = null;
    // Making the service and starting it run what waits for the main looper, which can be this run's stop.
    w.startingForOthers.add(number);
    try {
      ServiceController<? extends Service> c = w.create(j);
      // A run of no package: this process's own scheduler may have a job of the same id, and its work is not this run's.
      job = new RunningJob(w.app.getPackageName(), j.getId(), c, ShadowSimJobScheduler.startRun(null, null, j.getId()));
      // Cancelled before the service was there to be told: as on a device, never started.
      if (w.stoppedEarly.remove(number)) {
        w.startingForOthers.remove(number);
        done.accept(true);
        job.destroy();
        return;
      }
      System.err.println("[apksim] job " + j.getId() + " runs in " + j.getService().getShortClassName());
      job.start(j, parameters(j, namespace, expired, job));
    } catch (ReflectiveOperationException | RemoteException | RuntimeException e) {
      System.err.println("[apksim] job " + j.getId() + " failed: " + e);
      w.startingForOthers.remove(number);
      w.stoppedEarly.remove(number);
      done.accept(false);
      if (job != null) job.destroy();
      return;
    }
    ForAnother run = new ForAnother(job, done);
    w.startingForOthers.remove(number);
    if (w.stoppedEarly.remove(number)) job.stop();
    if (job.finished) ended(run);
    else w.forOthers.put(number, run);
  }

  /** The job was cancelled where it is scheduled. Main thread. */
  static void stopForAnother(long number) {
    BackgroundWork w = of(RuntimeEnvironment.getApplication());
    ForAnother run = w.forOthers.get(number);
    if (run != null) run.job().stop();
    else if (w.startingForOthers.contains(number)) w.stoppedEarly.add(number);
  }

  private static void ended(ForAnother run) {
    run.done().accept(!run.job().reschedule);  // first: onDestroy may end the process
    run.job().destroy();
  }

  /** This process is about to end: the jobs of others that called jobFinished, which on a device has reached the system by then. */
  static synchronized void tellFinished() {
    if (current == null) return;
    for (var e : current.forOthersSnapshot()) {
      if (e.getValue().job().finished && current.forOthers.remove(e.getKey(), e.getValue())) e.getValue().done().accept(!e.getValue().job().reschedule);
    }
  }

  private void endedAway(JobKey key, JobInfo j, boolean finished) {
    Away away = runningAway.remove(key);
    if (away == null) return;
    ShadowSimJobScheduler.Run run = away.run;
    boolean gone = ShadowSimJobScheduler.isCancelled(run)  // or another job by now, which has yet to run
        || ShadowSimJobScheduler.getPendingJob(key.pkg(), key.namespace(), key.id()) != j;
    if (gone) {
      firstSeen.remove(key);
      lastRun.remove(key);
      failures.remove(key);
    } else if (finished) {
      failures.remove(key);
      finished(key, run);
      System.err.println("[apksim] job " + key.id() + " finished");
    } else {
      backOff(key, j);
    }
    ShadowSimJobScheduler.endRun(run);
  }

  /**
   * The job, still pending, waits for its backoff before it is due again, longer each time in a row: as
   * JobSchedulerService.getRescheduleJobForFailureLocked. For a run that asked for it (jobFinished) or did not happen.
   */
  private void backOff(JobKey key, JobInfo j) {
    Failures before = failures.get(key);
    int n = before == null ? 1 : before.count() + 1;
    failures.put(key, new Failures(j, n));
    long wait = j.getInitialBackoffMillis();
    // Neither step wraps round: the linear product is not formed past the cap, and the cast of a huge double stops at it.
    wait = j.getBackoffPolicy() != JobInfo.BACKOFF_POLICY_LINEAR ? (long) Math.scalb((double) wait, n - 1)
        : wait > JobInfo.MAX_BACKOFF_DELAY_MILLIS / n ? JobInfo.MAX_BACKOFF_DELAY_MILLIS : wait * n;
    wait = Math.min(wait, JobInfo.MAX_BACKOFF_DELAY_MILLIS);
    long again = SystemClock.uptimeMillis() + wait;
    if (j.isPeriodic()) {
      lastRun.put(key, again - j.getIntervalMillis());
    } else {
      lastRun.remove(key);
      firstSeen.put(key, again - j.getMinLatencyMillis());
    }
    ShadowSimJobScheduler.backedOff(key.pkg(), key.namespace(), key.id(), wait);
    System.err.println("[apksim] job " + key.id() + " is due again in " + wait / 1000 + " s");
  }

  private void finished(JobKey key, RunningJob job) {
    JobInfo j = ShadowSimJobScheduler.getPendingJob(key.pkg(), key.namespace(), key.id());
    boolean again = job.reschedule && j != null && !ShadowSimJobScheduler.isCancelled(job.run);
    if (again) {
      backOff(key, j);
    } else {
      failures.remove(key);
      finished(key, job.run);
    }
    job.destroy();
    System.err.println("[apksim] job " + key.id() + (job.stopping ? " stopped: cancelled" : " finished"));
  }

  /** What a run that is over means for the schedule. */
  private void finished(JobKey key, ShadowSimJobScheduler.Run run) {
    JobInfo j = ShadowSimJobScheduler.getPendingJob(key.pkg(), key.namespace(), key.id());
    if (ShadowSimJobScheduler.isCancelled(run) || j == null || !j.isPeriodic()) {
      // A one-off job is done once it finishes, unless work was enqueued for it since: then it runs again. A cancelled or
      // replaced one is gone already, and a job of its id now is a new one.
      boolean primary = key.pkg().equals(app.getPackageName()) && key.namespace() == null;
      // (The primary scheduler's own cancel keeps Robolectric's map in step.)
      ShadowSimJobScheduler.cancelUnlessWorkWaits(primary ? app.getSystemService(JobScheduler.class) : null, run);
      firstSeen.remove(key);
      lastRun.remove(key);
    } else {
      ShadowSimJobScheduler.periodDone(key.pkg(), key.namespace(), key.id());
    }
  }

  /**
   * One run of a job: the system's end of the binder in its JobParameters. A device binds the job's service and calls
   * the IJobService it returns, which is JobService's own or, in a plain Service, that of a JobServiceEngine
   * (androidx.core's JobIntentService, which is how work enqueued for a job is usually done).
   */
  private static final class RunningJob extends IJobCallback.Stub {
    // Robolectric's instrumented Binder has this, which javac does not see (as LaunchBroadcasts').
    public Object $$robo$getData() {
      try {
        return Binder.class.getField("__robo_data__").get(this);
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException(e);
      }
    }

    private final String pkg;
    private final int id;
    private final ServiceController<? extends Service> service;
    private final ShadowSimJobScheduler.Run run;
    private volatile boolean finished;  // set from whichever thread the app works on; the service goes at the next tick
    private JobParameters params;
    private IJobService binder;  // null for a JobService
    private boolean stopping;
    private boolean reschedule;  // jobFinished asked for another run; written before finished
    private boolean starting;  // onStartJob has not answered; guarded by this, as the two below
    private Boolean asked;  // what a jobFinished said meanwhile: a device hears it after the answer
    private int askedMark;  // ShadowSimJobScheduler.nextWorkId when it was said

    RunningJob(String pkg, int id, ServiceController<? extends Service> service, ShadowSimJobScheduler.Run run) {
      this.pkg = pkg;
      this.id = id;
      this.service = service;
      this.run = run;
    }

    /** The service's code runs as its own package's on a desktop of several apps. */
    private void asPackage(Runnable r) {
      if (DesktopIpc.active) DesktopIpc.withPackage(pkg, r);
      else r.run();
    }

    void start(JobInfo j, JobParameters p) throws RemoteException {
      params = p;
      synchronized (this) {
        starting = true;
      }
      // A JobService is called directly: its onStartJob has run when `jobs run` answers.
      if (service.get() instanceof JobService s) {
        asPackage(() -> acknowledgeStartMessage(id, s.onStartJob(p)));
        return;
      }
      IBinder binder = service.get().onBind(new Intent().setComponent(j.getService()));
      if (binder == null) throw new IllegalStateException(j.getService().getShortClassName() + " returned no binder from onBind");
      this.binder = IJobService.Stub.asInterface(binder);
      this.binder.startJob(p);  // posts to the main thread; onStartJob's answer comes to the callback
    }

    /** Tells the service its job was cancelled; whether it wants another run (onStopJob's answer) counts for nothing then. */
    void stop() {
      if (finished || stopping) return;
      stopping = true;
      params.setStopReason(JobParameters.STOP_REASON_CANCELLED_BY_APP, JobParameters.INTERNAL_STOP_REASON_CANCELED, "cancelled by app");
      try {
        if (binder != null) {
          binder.stopJob(params);  // posts, as startJob; the answer comes to acknowledgeStopMessage
          return;
        }
        asPackage(() -> ((JobService) service.get()).onStopJob(params));
      } catch (RemoteException | RuntimeException e) {
        System.err.println("[apksim] job " + id + " failed to stop: " + e);
      }
      finished = true;
    }

    /**
     * Work the job left undone goes with it, as on a device; with AGAIN the job stays, and what the run held waits for its
     * next one. A run being stopped was cancelled, so what it asks counts for nothing.
     */
    private synchronized void finish(boolean again) {
      finish(again, Integer.MAX_VALUE);
    }

    /** As {@link #finish(boolean)}; work enqueued from {@code mark} on stays for the job's next run. */
    private synchronized void finish(boolean again, int mark) {
      if (finished) return;
      reschedule = again && !stopping;
      if (reschedule) ShadowSimJobScheduler.requeueWork(run);
      else ShadowSimJobScheduler.dropWork(run, mark);
      finished = true;
    }

    void destroy() {
      ShadowSimJobScheduler.endRun(run);
      try {
        asPackage(service::destroy);
      } catch (RuntimeException e) {
        System.err.println("[apksim] service " + service.get().getClass().getName() + " failed to end: " + e);
      }
      SystemLimits.destroyed(service.get());
    }

    @Override
    public synchronized void acknowledgeStartMessage(int jobId, boolean workOngoing) {
      starting = false;
      // A job with no work ongoing is over, whatever its jobFinished asked (JobServiceContext.handleStartedLocked).
      if (!workOngoing) finish(false, asked != null ? askedMark : Integer.MAX_VALUE);
      else if (asked != null) finish(asked, askedMark);
    }

    /**
     * JobServiceEngine posts jobFinished to the main thread, so one called in onStartJob reaches the system after
     * onStartJob's answer. ShadowSimJobService calls here at once, so it is kept until that answer.
     */
    @Override
    public synchronized void jobFinished(int jobId, boolean wantsReschedule) {
      if (!starting) {
        finish(wantsReschedule);
      } else if (asked == null) {
        asked = wantsReschedule;
        askedMark = ShadowSimJobScheduler.nextWorkId(run);
      }
    }

    @Override
    public void handleAbandonedJob(int jobId) {
      finish(false);
    }

    /** The next piece of work, or null; with none left and none in hand, the job is over without a jobFinished. */
    @Override
    public JobWorkItem dequeueWork(int jobId) {
      if (finished) return null;
      JobWorkItem next = ShadowSimJobScheduler.dequeueWork(run);
      // Not finish(): work enqueued from here on is for the job's next run. A cancelled run ends once it is told to stop.
      if (next == null && !ShadowSimJobScheduler.isWorking(run) && !ShadowSimJobScheduler.isCancelled(run)) finished = true;
      return next;
    }

    @Override
    public boolean completeWork(int jobId, int workId) {
      return ShadowSimJobScheduler.completeWork(run, workId);
    }

    @Override
    public void acknowledgeStopMessage(int jobId, boolean reschedule) {
      finished = true;
    }

    @Override
    public void acknowledgeGetTransferredDownloadBytesMessage(int jobId, int workId, long bytes) {}

    @Override
    public void acknowledgeGetTransferredUploadBytesMessage(int jobId, int workId, long bytes) {}

    @Override
    public void updateEstimatedNetworkBytes(int jobId, JobWorkItem work, long down, long up) {}

    @Override
    public void updateTransferredNetworkBytes(int jobId, JobWorkItem work, long down, long up) {}

    /** The notification of a user-initiated job, which the system posts for the app. */
    @Override
    public void setNotification(int jobId, int notificationId, Notification notification, int endPolicy) {}
  }

  /** jobs | jobs run [PKG] ID | services | alarms: this process's, and with --processes declared the others' after them. */
  String run(String[] a) {
    String here = runHere(a);
    if (!AppProcesses.on) return here;
    if (a.length == 1) {
      List<String> all = new ArrayList<>(here.equals("none") ? List.of() : List.of(here));
      for (var e : AppProcesses.work(a, null).entrySet()) {
        if (e.getValue().text().equals("none")) continue;
        for (String one : e.getValue().text().split(" ; ")) all.add("[" + e.getKey() + "] " + one);
      }
      return all.isEmpty() ? "none" : String.join(" ; ", all);
    }
    String id = a[a.length - 1];
    if (!here.equals(NO_JOB + String.join(" ", List.of(a).subList(2, a.length)))) return here;  // it ran here, or cannot
    // Only one's: two processes may each have a job with this id.
    for (var e : AppProcesses.work(new String[] {"jobs"}, null).entrySet()) {
      String theirs = " ; " + e.getValue().text();
      if (!theirs.contains(" ; " + id + ": ") && !theirs.contains("] " + id + ": ")) continue;  // [namespace] ID
      AppProcesses.Answer r = AppProcesses.work(a, e.getKey()).get(e.getKey());
      if (r == null) continue;
      String answer = "[" + e.getKey() + "] " + r.text();
      return r.failed() ? Answers.failed(answer) : answer;
    }
    return Answers.failed(here);
  }

  /** The jobs of this process's app that have started, in their service's process or here. */
  Set<JobKey> runningKeys() {
    Set<JobKey> keys = new HashSet<>(runningJobs.keySet());
    keys.addAll(runningAway.keySet());
    return keys;
  }

  private static final String NO_JOB = "no pending job ";

  String runHere(String[] a) {
    switch (a[0]) {
      case "jobs" -> {
        if (a.length == 3 && a[1].equals("run")) return runJobs(null, Integer.parseInt(a[2]));
        if (a.length == 4 && a[1].equals("run")) return runJobs(a[2], Integer.parseInt(a[3]));
        if (a.length > 1) return Answers.failed("usage: jobs [run [PKG] ID]");
        List<String> out = new ArrayList<>();
        String primaryPkg = app.getPackageName();
        for (ShadowSimJobScheduler.PendingJob pj : ShadowSimJobScheduler.allPendingJobs()) {
          JobInfo j = pj.job();
          JobKey key = new JobKey(pj.pkg(), pj.namespace(), j.getId());
          String prefix = (DesktopIpc.active && !pj.pkg().equals(primaryPkg) ? pj.pkg() + "/" : "")
              + (pj.namespace() != null ? "[" + pj.namespace() + "] " : "");
          out.add(prefix + j.getId() + ": " + j.getService().getShortClassName()
              + (j.isPeriodic() ? " every " + j.getIntervalMillis() / 1000 + " s" : "")
              + (j.isRequireCharging() || j.isRequireDeviceIdle() ? " (waits for charging/idle)" : "")
              + (runningJobs.containsKey(key) || runningAway.containsKey(key) ? " running" : ""));
        }
        return out.isEmpty() ? "none" : String.join(" ; ", out);
      }
      case "services" -> {
        return services.isEmpty() ? "none" : services.keySet().stream().map(ComponentName::getClassName).collect(java.util.stream.Collectors.joining(", "));
      }
      default -> {
        List<String> out = new ArrayList<>();
        android.app.AlarmManager am = app.getSystemService(android.app.AlarmManager.class);
        for (ShadowAlarmManager.ScheduledAlarm s : shadowOf(am).getScheduledAlarms()) {
          out.add("type " + s.getType() + " at " + s.getTriggerAtMs() + (s.getIntervalMs() > 0 ? " every " + s.getIntervalMs() + " ms" : ""));
        }
        return out.isEmpty() ? "none" : String.join(" ; ", out);
      }
    }
  }
}
