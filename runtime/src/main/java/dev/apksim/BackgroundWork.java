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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowAlarmManager;

/**
 * Work that runs outside activities, which Robolectric records and a device's system server would run: started
 * services (startService, startForegroundService), JobScheduler jobs (and so WorkManager's SystemJobService), and
 * alarms (fired by Robolectric itself once {@link #enableAlarms} is on, as the clock reaches them). Jobs run when their
 * delay has passed; network and battery constraints count as met, charging and idle ones wait for `jobs run ID`.
 */
final class BackgroundWork {
  private final Application app;
  private final Map<String, ServiceController<? extends Service>> services = new HashMap<>();
  private final Map<Integer, Long> firstSeen = new HashMap<>();  // job id -> uptime it was first seen
  private final Map<Integer, Long> lastRun = new HashMap<>();
  private final Map<Integer, RunningJob> runningJobs = new HashMap<>();
  private int startId;

  BackgroundWork(Application app) {
    this.app = app;
  }

  /** Before the app runs: Robolectric then fires alarms itself when the clock reaches them. */
  static void enableAlarms() {
    ShadowAlarmManager.setAutoSchedule(true);
  }

  private final Map<String, ServiceController<? extends Service>> bound = new HashMap<>();

  /**
   * Makes bindService(intent) connect to this app service, created now and kept: Robolectric connects a binding only
   * to a binder registered for it. In-process, the binder is the service's own object, as with a local service.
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
    startServices();
    if (LazySystemServices.isLoaded("jobscheduler")) runJobs(-1);
  }

  private void startServices() {
    Intent si;
    while ((si = shadowOf(app).getNextStartedService()) != null) {
      ComponentName c = si.getComponent();
      if (c == null) {
        ResolveInfo r = app.getPackageManager().resolveService(si, 0);
        if (r == null || r.serviceInfo == null) {
          System.err.println("[apksim] no service for " + si);
          continue;
        }
        c = new ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
      }
      if (!c.getPackageName().equals(app.getPackageName())) {
        System.err.println("[apksim] service outside the app, ignored: " + c.flattenToShortString());
        continue;
      }
      try {
        ServiceController<? extends Service> s = services.get(c.getClassName());
        if (s == null) {
          Class<? extends Service> cls = Class.forName(c.getClassName(), true, app.getClassLoader()).asSubclass(Service.class);
          s = Robolectric.buildService(cls, si).create();
          services.put(c.getClassName(), s);
          System.err.println("[apksim] service started: " + c.getShortClassName());
        }
        s.withIntent(si).startCommand(0, ++startId);
      } catch (ReflectiveOperationException | RuntimeException e) {
        System.err.println("[apksim] service " + c.getShortClassName() + " failed to start: " + e);
      }
    }
    services.entrySet().removeIf(e -> {
      if (!shadowOf(e.getValue().get()).isStoppedBySelf()) return false;
      e.getValue().destroy();
      SystemLimits.destroyed(e.getValue().get());
      System.err.println("[apksim] service stopped: " + e.getKey());
      return true;
    });
  }

  /** Runs due jobs, or with force >= 0 that job now whatever its constraints. */
  private String runJobs(int force) {
    JobScheduler js = app.getSystemService(JobScheduler.class);
    long now = SystemClock.uptimeMillis();
    String result = force >= 0 ? "no pending job " + force : null;
    runningJobs.entrySet().removeIf(e -> {
      if (ShadowSimJobScheduler.isCancelled(e.getValue().run)) e.getValue().stop();
      if (!e.getValue().finished) return false;
      finished(js, e.getKey(), e.getValue());
      return true;
    });
    for (JobInfo j : js.getAllPendingJobs()) {
      if (runningJobs.containsKey(j.getId())) continue;
      long seen = firstSeen.computeIfAbsent(j.getId(), id -> now);
      Long last = lastRun.get(j.getId());
      boolean due = j.isPeriodic() ? last == null || now - last >= j.getIntervalMillis() : last == null && now - seen >= j.getMinLatencyMillis();
      boolean waits = j.isRequireCharging() || j.isRequireDeviceIdle();
      if (j.getId() == force || (due && !waits)) result = run(js, j);
    }
    return result;
  }

  private String run(JobScheduler js, JobInfo j) {
    try {
      Class<? extends Service> cls = Class.forName(j.getService().getClassName(), true, app.getClassLoader()).asSubclass(Service.class);
      RunningJob job = new RunningJob(j.getId(), Robolectric.buildService(cls).create());
      JobParameters p = new JobParameters(job, null, j.getId(), j.getExtras(), j.getTransientExtras(), j.getClipData(), 0, false,
          j.isExpedited(), j.isUserInitiated(), null, null, null);
      lastRun.put(j.getId(), SystemClock.uptimeMillis());
      System.err.println("[apksim] job " + j.getId() + " runs in " + j.getService().getShortClassName());
      runningJobs.put(j.getId(), job);
      job.start(j, p);
      if (job.finished) {
        runningJobs.remove(j.getId());
        finished(js, j.getId(), job);
      }
      return "ran job " + j.getId();
    } catch (ReflectiveOperationException | RemoteException | RuntimeException e) {
      RunningJob job = runningJobs.remove(j.getId());
      if (job != null) job.destroy();
      System.err.println("[apksim] job " + j.getId() + " failed: " + e);
      return "job " + j.getId() + " failed: " + e;
    }
  }

  private void finished(JobScheduler js, int id, RunningJob job) {
    boolean cancelled = ShadowSimJobScheduler.isCancelled(job.run);
    JobInfo j = js.getPendingJob(id);
    if (cancelled || j == null || !j.isPeriodic()) {
      // A one-off job is done once it finishes, unless work was enqueued for it since: then it runs again. A cancelled one
      // is gone already, and a job of its id now is a new one.
      ShadowSimJobScheduler.cancelUnlessWorkWaits(js, job.run);
      firstSeen.remove(id);
      lastRun.remove(id);
    }
    job.destroy();
    System.err.println("[apksim] job " + id + (cancelled ? " stopped: cancelled" : " finished"));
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

    private final int id;
    private final ServiceController<? extends Service> service;
    private final ShadowSimJobScheduler.Run run;
    private volatile boolean finished;  // set from whichever thread the app works on; the service goes at the next tick
    private JobParameters params;
    private IJobService binder;  // null for a JobService
    private boolean stopping;

    RunningJob(int id, ServiceController<? extends Service> service) {
      this.id = id;
      this.service = service;
      run = ShadowSimJobScheduler.startRun(id);
    }

    void start(JobInfo j, JobParameters p) throws RemoteException {
      params = p;
      // A JobService is called directly: its onStartJob has run when `jobs run` answers.
      if (service.get() instanceof JobService s) {
        acknowledgeStartMessage(id, s.onStartJob(p));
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
        ((JobService) service.get()).onStopJob(params);
      } catch (RemoteException | RuntimeException e) {
        System.err.println("[apksim] job " + id + " failed to stop: " + e);
      }
      finished = true;
    }

    /** Work the job left undone goes with it, as on a device. */
    private synchronized void finish() {
      if (finished) return;
      ShadowSimJobScheduler.dropWork(run);
      finished = true;
    }

    void destroy() {
      ShadowSimJobScheduler.endRun(run);
      service.destroy();
      SystemLimits.destroyed(service.get());
    }

    @Override
    public void acknowledgeStartMessage(int jobId, boolean workOngoing) {
      if (!workOngoing) finish();
    }

    @Override
    public void jobFinished(int jobId, boolean reschedule) {
      finish();
    }

    @Override
    public void handleAbandonedJob(int jobId) {
      finish();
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

  /** jobs | jobs run ID | services | alarms */
  String run(String[] a) {
    switch (a[0]) {
      case "jobs" -> {
        if (a.length > 2 && a[1].equals("run")) return runJobs(Integer.parseInt(a[2]));
        List<String> out = new ArrayList<>();
        for (JobInfo j : app.getSystemService(JobScheduler.class).getAllPendingJobs()) {
          out.add(j.getId() + ": " + j.getService().getShortClassName() + (j.isPeriodic() ? " every " + j.getIntervalMillis() / 1000 + " s" : "")
              + (j.isRequireCharging() || j.isRequireDeviceIdle() ? " (waits for charging/idle)" : "")
              + (runningJobs.containsKey(j.getId()) ? " running" : ""));
        }
        return out.isEmpty() ? "none" : String.join(" ; ", out);
      }
      case "services" -> {
        return services.isEmpty() ? "none" : String.join(", ", services.keySet());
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
