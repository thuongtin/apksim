# The shared-JVM plugin's reflective calls match the runtime

- PR: #162, on thuongtin/apksim
- Why: `GuestPackage` looked up `AppTasks.startInTask(int, Supplier)` while the method takes `AppTasks.Make`, so a second
  app in `--shared-jvm` crashed as it opened an activity. Nothing checked the plugin against the runtime without
  launching it.
- Behavior to keep:
  - A second app opens an activity in `--shared-jvm`.
  - Every method the plugin looks up by name and parameter types exists, which a quick check holds.
- Touches:
  - Upstream files changed:
    - `scripts/shared-jvm/GuestPackage.java`: the `AppTasks.Make` argument
    - `scripts/run-quick-checks.py`: the check's row
    - `docs/internals/scripts-docs-ci.md`: the script
  - New files of the fork:
    - `scripts/check-shared-jvm-signatures.sh`: the check
    - `scripts/shared-jvm-signatures.java`
- Proof: `scripts/check-shared-jvm-signatures.sh`, and `python3 scripts/shared-jvm-check.py --ipc` by hand on the Mac.
- On upstream sync: keep the check; drop the `GuestPackage` change when upstream's matches its own method.
