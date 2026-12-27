# Bring in upstream through 08ab114cf without losing the fork's device behavior

- PR: #137 on thuongtin/apksim
- Why: upstream's 31 commits meet the fork in the keyboard window, the launch of an app, the checks of several processes
  and of seed walks, and add a workflow, a GL path and check scripts that did not know the fork's rules.
- Behavior to keep:
  - The keyboard stays above the bar at the bottom by the bar's own height (`barsNav`, three buttons included), which
    replaces the fork's fixed 48 dp over the home indicator.
  - `-Dapksim.logcat` and `logcat on` go through `AdbLog.showOn`. An app still takes its data slot before it is made
    (`AppDataSlot`), not through upstream's `Host.usePersistentDataDir`.
  - `stats` keeps the fork's `data=` and `inputMerged=` beside upstream's `drawn=` and `glFrames=`.
  - `main-triage.yml` runs only in aglose/apksim. A run in a fork would create its `main-triage` environment, and its
    script names upstream.
  - A view's GL frame stays on the GPU only for a context from ES 2 up (gl10-interface).
  - A run of `snapshot.py`, whose `APKSIM_HOME` is a folder inside the real state folder, still cannot read the
    real folder's `browser/` (instance-browser): the launcher closes the `browser/` above an overriding
    `-Dapksim.cacheRoot`. Not done: the instance's own browser and `--google-sign-in` do not work inside a snapshot
    run.
  - With `--processes declared`, a notification or channel change that a process makes before it attaches is still
    acknowledged (`AppProcesses.acknowledge`), so later changes from other processes reach it. Upstream's ACK goes
    only to an attached process. A cancel or a deletion made before it attached reaches it too.
  - Upstream's new output folders are kept or removed as before, and say so to `check-temp-files.py`.
- Touches:
  - Upstream files changed:
    - `native/simwindow.m`, `runtime/src/main/java/dev/apksim/Host.java`, `runtime/src/main/java/dev/apksim/TestActivities.java`: the merge of both sides
    - `runtime/src/main/java/dev/apksim/video/EglWindow.java`: `keep`, an ES 1 context
    - `scripts/replaced-class-check.sh`: the ES 1 renderer while nothing shows the screen
    - `scripts/app-processes-check.sh`, `scripts/check-use.sh`, `scripts/crawl-diff-seed-check.py`, `scripts/run-quick-checks.py`: both sides' cases
    - `scripts/avd.sh`, `scripts/coverage-check.py`, `scripts/flutter-run-check.py`, `scripts/snapshot.py`: `# temp:` notes
    - `testapks/process-fixture/AndroidManifest.xml`, `process-fixture.apk`: both sides' manifest, rebuilt from the merged source
    - `.github/workflows/main-triage.yml`: the repository condition
    - `runtime/src/main/java/dev/apksim/AppProcesses.java`: the late acknowledgement; `testapks/process-fixture`: its case
    - `apksim`: the `browser/` above an overriding `-Dapksim.cacheRoot`; `scripts/check-sandbox-writes.sh`: its case
    - `docs/internals/adb.md`, `app-processes.md`, `scripts-docs-ci.md`, `website/pages/automation.md`, `limitations.md`
  - New files of the fork: none
- Proof:
  `python3 scripts/run-quick-checks.py -j 4`, `scripts/replaced-class-check.sh`, `scripts/app-processes-check.sh`,
  `python3 scripts/check-temp-files.py`, `scripts/check-sandbox-writes.sh`, `python3 scripts/main-triage-check.py`.
- On upstream sync: keep the `main-triage` condition while the fork has no triage hook. Drop `acknowledge` when
  upstream passes the fixture's two "before the process attached" cases without them. Drop the ES 1 test in `keep` when
  upstream passes `replaced-class-check.sh`'s `GLSurfaceView-es1-unseen` without it.
- Depends on: gl10-interface, data-folder-before-app, device-pixels-and-named-slot, keys-through-input-stages,
  declared-process-slot, checks-temp-files, instance-browser.
