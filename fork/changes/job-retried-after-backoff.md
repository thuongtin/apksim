# A job that asks to be run again is, after its backoff, and an early stop is not lost

- PR: #162, on thuongtin/apksim
- Why: `jobFinished(params, true)` ended the job here: it left the pending jobs and never ran again. A device reschedules
  it (`JobSchedulerService.getRescheduleJobForFailureLocked`). In another process, a stop that arrived while the service's
  `onCreate` ran was dropped, and the cancelled job started anyway.
- Behavior to keep:
  - A run that ends with `jobFinished(params, true)` is due again after the job's linear or exponential backoff, up to
    `MAX_BACKOFF_DELAY_MILLIS`, one-off, periodic and namespaced jobs alike. The work it had not completed goes back to
    the job.
  - A job cancelled, or scheduled again, while the run is on is not rescheduled.
  - A run in another process (`--processes declared`) answers the same to the process that holds the job.
  - There, a job cancelled while its service is being made is never started.
  - One place computes the backoff: `BackgroundWork.backOff`.
- Not done: a reschedule asked for with `onStopJob`. The only stop of a run here is the app's own cancel or replacement,
  after which a device does not reschedule either.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/BackgroundWork.java`: `backOff`, `finished`, and `RunningJob`'s `reschedule`
    - `runtime/src/main/java/dev/apksim/ShadowSimJobScheduler.java`: `requeueWork`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/Settings.kt`: the Retrying jobs row, and
      `FeatureRow` made internal
    - `testapks/composeapp/app/src/main/AndroidManifest.xml`: the services
    - `testapks/process-fixture/src/dev/apksim/processes/MainActivity.java`, `RemoteJob.java`, `App.java`: the jobs checks, and `process-fixture.apk`
    - `scripts/app-processes-check.sh`: the checks for another process
    - `docs/internals/control-commands.md`: "Background work"
    - `docs/internals/scripts-docs-ci.md`: the script
  - New files of the fork:
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/RetryJobs.kt`
- Proof: `scripts/job-check.sh` (the `second runs` line) and `scripts/app-processes-check.sh` ("jobFinished(true)", "a stop that comes"),
  both by hand on the Mac.
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: job-service-engine.md, job-replaced-by-schedule.md
