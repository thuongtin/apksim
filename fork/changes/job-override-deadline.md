# A job runs at its override deadline

- PR: #170, on thuongtin/apksim
- Why: `setOverrideDeadline` was saved and never used, so a job waiting for charging or idle did not run.
- Behavior to keep:
  - At the deadline the job runs whatever its latency and constraints, told `isOverrideDeadlineExpired()`; a job that
    backed off has none; a persisted one's passes by the wall clock while the app is closed. The ART engine too.
  - On ART a `JobInfo` read from a Parcel has a deadline only if the written one had: unset is not a deadline of 0.
  - On ART a time too large to add to the clock (`Long.MAX_VALUE` as a latency, deadline, period, backoff or content
    delay) stays in the far future (`Jobs.after`), not wrapped into the past.
  - On ART a periodic job that ran after backing off waits for the end of the period it was in (`Jobs.finished`):
    counting from `Long.MAX_VALUE` overflowed, so it never ran again, or with a deadline, over and over.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/ShadowSimJobScheduler.java`: `DEADLINES`, `deadlineExpired`
    - `runtime/src/main/java/dev/apksim/BackgroundWork.java`: `runJobs`, `runJob`, `parameters`, `runForAnother`
    - `runtime/src/main/java/dev/apksim/AppProcesses.java`: a run in another process carries the flag
    - `art/src/dev/apksim/art/Jobs.java`: the same
    - `art/src/dev/apksim/art/Parcels.java`: `writeJobInfo`, `readJobInfo`
    - `scripts/job-persist-check.sh`, `testapks/job-fixture/`
- Proof: `scripts/job-persist-check.sh` and `scripts/art-processes-check.py` (after `scripts/build-art.sh`).
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: none.
