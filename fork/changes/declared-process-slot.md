# One device and data slot for an app's declared processes

- PR: #130 on thuongtin/apksim, extending #106, #110 and #117 to declared processes
- Why: a second JVM must not reserve the next free slot, reset live data or start with a different phone.
- Behavior to keep:
  - The default process owns both locks. Children read its locale, use its data and device folders and never wipe them.
  - A child may read the shared Health Connect file, but a mutation of its private copy never queues a write over the parent's newer records.
  - The phone options, serial, Android ID, network isolation and browser proxy follow the launch, including a named slot.
  - Each process sees the same declared `--peer` packages at onCreate, subject to its manifest queries.
  - The parent's current grants apply at attach. Later grants and revocations reach a running service. Children exit with the parent.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/AppProcesses.java`: private launch file and permission snapshot
    - `runtime/src/main/java/dev/apksim/Storage.java`, `InstallState.java`: early slot and permission selection without loading binder classes in the slot lock check
    - `runtime/src/main/java/dev/apksim/health/Health.java`: only the slot owner can queue a store write
    - `scripts/app-processes-check.sh`, `testapks/process-fixture/src/dev/apksim/processes/App.java`, `MainActivity.java`: compare the two processes before onCreate
    - `testapks/process-fixture/AndroidManifest.xml`, `scripts/ci-smoke.sh`: query two companion fixtures and supply them on the smoke leg
    - `testapks/process-fixture/process-fixture.apk`: rebuilt with the checks
    - `scripts/health-store-check.py`: check a stale writer in the remote process against the parent file
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/AppDataSlot.java`: keep a live shared slot intact
- Proof: `python3 scripts/health-store-check.py APP.apk`, `scripts/app-processes-check.sh`, `scripts/check-slot-lock.sh`, `python3 scripts/permission-persist-check.py STATE_DIR APP.apk` and `python3 scripts/phone-identity-check.py` in an isolated state directory.
  For just the stale writer check, run `python3 scripts/health-store-check.py APP.apk DeclaredProcess.test_stale_writer`.
  The child reads one record before the parent writes another. A child mutation must leave the parent's bytes intact before and after quit.
- On upstream sync: keep the early slot path and the private launch options until upstream covers them and the proofs pass.
- Depends on: data-folder-before-app, slot-lock-beside-data, runtime-permissions-kept, simulated-phone-identity, instance-browser-proxy.
