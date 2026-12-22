# Jobs of a JobServiceEngine, and the work enqueued for a job

- PR: #50, on thuongtin/apksim
- Why: a job's service need not be a `JobService`. `JobIntentService` and others are plain services whose `onBind` answers
  with a `JobServiceEngine`'s binder: their jobs failed with a `ClassCastException`, and work given with
  `JobScheduler.enqueue` was lost.
- Behavior to keep:
  - A job runs in any service whose binder is an `IJobService`, through the platform's own messages.
  - `dequeueWork` hands each piece of enqueued work out once, in order, with its delivery count, and the job is over when
    the last is completed.
  - Each enqueue is a piece of its own, a copy of the caller's object, and one that arrives as the job ends is not lost.
  - Work enqueued for a job that is running reaches that run.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/BackgroundWork.java`: `RunningJob`
    - `runtime/src/main/java/dev/apksim/ShadowSimJobScheduler.java`: `enqueue` keeps the work with the job's id
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/Settings.kt`: `TripWorkService` and the Background row
    - `testapks/composeapp/app/src/main/AndroidManifest.xml`: the service
    - `docs/internals/control-commands.md`: "Background work"
    - `docs/internals/instrumentation-tests.md`: the job scheduler's entry
    - `docs/internals/scripts-docs-ci.md`: the script
  - New files of the fork:
    - `scripts/job-check.sh`: the check
- Proof: `scripts/job-check.sh`, after `scripts/build.sh` and a build of the test app. It launches the app, because jobs
  do not run in a test run.
- On upstream sync: drop this change when upstream passes the proof without it.
