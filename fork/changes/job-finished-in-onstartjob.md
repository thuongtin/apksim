# A jobFinished called in onStartJob is heard after onStartJob's answer

- PR: #165, on thuongtin/apksim
- Why: a JobService is called directly, so `jobFinished(params, true)` inside an onStartJob that returned false was heard
  first and the job ran again. A device posts it to the main thread and has the answer first: the job is over.
- Behavior to keep:
  - `jobFinished` in onStartJob, from the main thread or another, counts only if onStartJob answers true; the first one's
    answer is the run's. The same with `--processes declared`, and for a `JobServiceEngine`.
  - Work enqueued after such a call is for the job's next run.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/BackgroundWork.java`: `RunningJob`'s `starting`, `asked`, `acknowledgeStartMessage`
      and `jobFinished`
    - `runtime/src/main/java/dev/apksim/ShadowSimJobScheduler.java`: `nextWorkId`, and `dropWork` up to a mark
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/Settings.kt`: the jobs
    - `testapks/composeapp/app/src/main/AndroidManifest.xml`: their services
    - `testapks/process-fixture`: the same in another process, and `process-fixture.apk`
    - `scripts/app-processes-check.sh`
    - `scripts/adb-check.py`: the longer Settings tab scrolls its Background button under the app bar, so the check
      scrolls back to it
    - `docs/internals/control-commands.md`, `docs/internals/app-processes.md`
  - New files of the fork:
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/FinishJobs.kt`
- Proof: `scripts/job-check.sh` and `scripts/app-processes-check.sh`, by hand on the Mac.
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: job-service-engine.md, job-retried-after-backoff.md
