# Jobs of a JobServiceEngine, and the work enqueued for a job

- PR: #50, on thuongtin/apksim
- Why: a job's service need not be a `JobService`. `JobIntentService` and others are plain services whose `onBind` answers
  with a `JobServiceEngine`'s binder: their jobs failed with a `ClassCastException`, and work given with
  `JobScheduler.enqueue` was lost.
- Behavior to keep:
  - A job runs in any service whose binder is an `IJobService`, through the platform's own messages.
  - `dequeueWork` hands each piece of enqueued work out once, in order, with its delivery count, and the job is over when
    the last is completed.
  - Each enqueue is a piece of its own, a copy of the caller's object. One that arrives as the job ends is not lost: after
    `jobFinished`, of a `JobService` too, or after the last `dequeueWork`, it is for the job's next run.
  - Work enqueued for a job that is running reaches that run.
  - A job cancelled while it runs (`cancel`, `cancelAll`) gets `onStopJob`, takes no more work, and may still complete the
    piece it holds: `completeWork` does not throw. A job enqueued under the id again starts a run of its own, with its own
    work, once the old one has stopped.
  - With `--processes declared`, a job whose service declares another process runs there, `JobServiceEngine` services
    too (`runForAnother` uses `RunningJob`); one with enqueued work runs in the default process, which holds the work. A
    cancel reaches the other process as `onStopJob`.
- Not done: enqueued work handed to another process. A reschedule asked for with `jobFinished` or `onStopJob`, `onStopJob` for a job that is replaced while it runs,
  and a job that schedules its own id again as it ends without enqueuing work (it is cancelled when its run is over).
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/BackgroundWork.java`: `RunningJob`, and `finished`, for a run whose job was cancelled
    - `runtime/src/main/java/dev/apksim/ShadowSimJobScheduler.java`: `enqueue` keeps the work with the job's
      id, `Run` what a run has taken, and `ShadowSimJobService` tells the run of `jobFinished` at once
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: the shadow's row
    - `runtime/src/main/java/dev/apksim/AppProcesses.java`: `runJob` answers what stops the run, `JOB_STOP`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/Settings.kt`: `TripWorkService`,
      `CancelledWorkService`, `LateWorkJob`, and the Background and Ending jobs rows
    - `testapks/composeapp/app/src/main/AndroidManifest.xml`: the services
    - `docs/internals/control-commands.md`: "Background work"
    - `docs/internals/instrumentation-tests.md`: the job scheduler's entry
    - `docs/internals/scripts-docs-ci.md`: the script
  - New files of the fork:
    - `scripts/job-check.sh`: the check
- Proof: `scripts/job-check.sh`, after `scripts/build.sh` and a build of the test app. It launches the app, because jobs
  do not run in a test run. No CI job runs it: run it by hand on the Mac after an upstream sync or a change to jobs.
- On upstream sync: drop this change when upstream passes the proof without it.
