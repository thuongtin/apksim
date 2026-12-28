# A job scheduled again under its own id replaces the old one

- PR: #159, on thuongtin/apksim
- Why: in the default process mode, `schedule` of an id whose run had not been put away yet lost the new job: the old
  run's end cancelled it. A run that was on was not stopped, and a one-off job put in the place of a periodic one never ran.
- Behavior to keep:
  - As `JobSchedulerService.scheduleAsPackage`: a schedule, or an enqueue with a changed `JobInfo`, replaces the job. A
    run that is on gets `onStopJob`, and its end does not touch the new job, which runs once.
  - A job replaced while its service's `onCreate` runs (from it or from another thread) is neither started nor stopped.
  - The new job's latency, period and backoff count from its own scheduling.
  - The replaced run's work goes to the new job, what it had taken and not completed first.
  - An enqueue with an unchanged `JobInfo` adds the work and leaves the job and its run alone.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/ShadowSimJobScheduler.java`: `replaced`, `PendingJob`'s `scheduling`, and
      `enqueue` keeping an unchanged job
    - `runtime/src/main/java/dev/apksim/BackgroundWork.java`: `schedulings` in `runJobs`, and `runJob`
      beginning the run before it makes the service
    - `runtime/src/main/java/dev/apksim/Dumpsys.java`: `PendingJob`'s new component
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/Settings.kt`: `ReplacedJob`, `RemadeJob`,
      `SlowRemadeJob`, `HeldWorkService`, the Replacing jobs row
    - `testapks/composeapp/app/src/main/AndroidManifest.xml`: their services
    - `testapks/process-fixture/src/dev/apksim/processes/MainActivity.java`: the jobs checks
  - New files of the fork:
    - `testapks/process-fixture/src/dev/apksim/processes/SharedJob.java`: two processes' runs in a third, and where a
      job with work runs
- Proof: `scripts/job-check.sh` (the `replaced` line) and `scripts/app-processes-check.sh` ("told to stop"), both by
  hand on the Mac.
- On upstream sync: keep the run's end from cancelling a job scheduled after it began.
- Depends on: job-service-engine.md
