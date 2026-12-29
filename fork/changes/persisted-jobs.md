# Persisted jobs survive closing the app

- PR: #168, on thuongtin/apksim
- Why: a job scheduled with `setPersisted(true)` was kept in memory only, so closing the app lost it. On a device it is
  still there after a restart.
- Behavior to keep:
  - Opened again on the same data, persisted jobs and their work are pending in `Application.onCreate` and run when due;
    other jobs are gone.
  - AOSP 17's rules: `RECEIVE_BOOT_COMPLETED`, no work item with an Intent, at most 100,000 items, delay and deadline as
    wall clock times, a job whose service is gone dropped.
  - A damaged, cut or other-version file is ignored and the app opens; `--fresh` clears the jobs; test runs keep none.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/ShadowSimJobScheduler.java`
    - `runtime/src/main/java/dev/apksim/BackgroundWork.java`
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`
    - `runtime/src/main/java/dev/apksim/AppDataSlot.java`
    - `runtime/src/main/java/dev/apksim/SlotDevice.java`
    - `docs/internals/storage-and-device.md`, `control-commands.md`, `app-processes.md`, `scripts-docs-ci.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/PersistedJobs.java`
    - `testapks/job-fixture/`: the app the check launches
    - `scripts/job-persist-check.sh`
- Proof: `scripts/job-persist-check.sh`, by hand on the Mac.
- On upstream sync: drop this change when upstream passes the proof without it.
