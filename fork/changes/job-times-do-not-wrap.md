# A job's times too large for the clock do not wrap into the past

- PR: #175, on thuongtin/apksim
- Why: a linear backoff times the failures, and the clock plus a latency, deadline or period of `Long.MAX_VALUE`,
  overflowed: the job was due at once, over and over.
- Behavior to keep:
  - A backoff is never more than `JobInfo.MAX_BACKOFF_DELAY_MILLIS`; any other time too large for the clock stays far
    ahead (`ShadowSimJobScheduler.after`), in a job scheduled now and in one read back from disk.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/ShadowSimJobScheduler.java`: `add`, `window`, `backedOff`, `deadline`, `restore`
      and `after`
    - `runtime/src/main/java/dev/apksim/BackgroundWork.java`: `runJobs`, `backOff`
    - `docs/internals/control-commands.md`: "Background work"
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/PersistedJobs.java`: a file of an earlier entry, changed here
    - `testapks/job-fixture/`, `scripts/job-persist-check.sh`: the checks
- Proof: `scripts/job-persist-check.sh` (the "huge" checks).
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: job-retried-after-backoff.md, persisted-jobs.md
