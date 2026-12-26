# One device and data slot for an app's declared processes

- PR: #106, #110 and #117 on thuongtin/apksim, extended to declared processes in the sync to 7f473e098
- Why: a second JVM must not reserve the next free slot, reset live data or start with a different phone.
- Behavior to keep:
  - The default process owns both locks. Children read its locale, use its data and device folders and never wipe them.
  - The phone options, serial, Android ID, network isolation and browser proxy follow the launch, including a named slot.
  - The parent's current grants apply at attach. Later grants and revocations reach a running service. Children exit with the parent.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/AppProcesses.java`: private launch file and permission snapshot
    - `runtime/src/main/java/dev/apksim/Storage.java`, `InstallState.java`: early slot and permission selection
    - `scripts/app-processes-check.sh`, `testapks/process-fixture/src/dev/apksim/processes/App.java`, `MainActivity.java`: compare the two processes before onCreate
    - `testapks/process-fixture/process-fixture.apk`: rebuilt with the checks
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/AppDataSlot.java`: keep a live shared slot intact
- Proof: `scripts/app-processes-check.sh`, `scripts/check-slot-lock.sh`, `python3 scripts/permission-persist-check.py STATE_DIR APP.apk` and `python3 scripts/phone-identity-check.py` in an isolated state directory.
- On upstream sync: keep the early slot path and the private launch options until upstream covers them and the proofs pass.
- Depends on: data-folder-before-app, slot-lock-beside-data, runtime-permissions-kept, simulated-phone-identity, instance-browser-proxy.
