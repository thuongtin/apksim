# Bring in upstream through 2fc0d4ede with its watch faces, job namespaces and early process names, keeping the fork's job replacement and notification replay

- PR: #160, on thuongtin/apksim
- Why: upstream's 11 commits change the same job and app-process code as the fork's job replacement and notification
  replay, and add a scheduled workflow whose defaults write to aglose/apksim.
- Behavior to keep:
  - A job that runs in another process is told its namespace, and still follows job-replaced-by-schedule and
    job-service-engine: `runningAway` keeps the stop callback, the run begins before the service is made, and the run
    numbers carry the process.
  - A change a process makes before it attaches is acknowledged, removals included: the fork's `acknowledge(from, ack)`
    and `missed` stand in for upstream's `acks`, which does not replay a cancel or a deletion.
  - Another app's broadcast finds a manifest receiver of the app's other processes by its manifest class name
    (`ManifestReceivers.className`), not by the class of its lazy stand-in.
  - `agent-review.yml` runs only in aglose/apksim, and `scripts/agent-review.py post` writes to thuongtin/apksim unless
    told otherwise.
  - `ShadowSimPackageManager.getResourcesForApplication`, new upstream, asks `ActivityThread.currentPackageName()` for
    the app's own package as the fork's other calls there do: the fork has no `ownPackage()`.
  - The external files and cache folders are upstream's, a device's `Android/data/PKG/files` and `/cache`. What an app
    wrote to the old folders (`Android/data/PKG` itself and `PKG-cache`) stays there and is not moved.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/BackgroundWork.java`: `forOthers`, `runForAnother`, `ended`, `destroy`, `runningKeys`
    - `runtime/src/main/java/dev/apksim/AppProcesses.java`: `runJob`, the job and ended transactions, peer broadcasts
    - `runtime/src/main/java/dev/apksim/Dumpsys.java`, `Host.java`, `runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`
    - `.github/workflows/agent-review.yml`: the repository condition; `scripts/agent-review.py`: the default of `--repo`
    - `testapks/process-fixture/src/dev/apksim/processes/MainActivity.java`: the fork's and upstream's cases of what a
      process does before it attaches, with the process ended in between; `App.java`, `RemoteProvider.java`
    - `scripts/run-quick-checks.py`, `scripts/suites-check.py`, `licenses/components.tsv`, `THIRD-PARTY-NOTICES.md`
    - `docs/internals/app-processes.md`, `control-commands.md`, `scripts-docs-ci.md`, `test-app.md`,
      `website/pages/automation.md`, `limitations.md`
  - New files of the fork: none
- Proof:
  `python3 scripts/run-quick-checks.py -j 4`, `scripts/job-check.sh`, `scripts/app-processes-check.sh`,
  `scripts/check-mac-handoff.py`, `python3 scripts/agent-review.py --self-test`.
- On upstream sync: keep the `agent-review.yml` condition while the fork has no use for the status. Drop the fork's
  `missed` replay only when upstream passes the fixture's "cancelled here before its process attached" case without it.
- Depends on: job-replaced-by-schedule, job-service-engine, lazy-manifest-receivers, upstream-08ab114cf.
