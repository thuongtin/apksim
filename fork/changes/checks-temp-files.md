# Checks that remove their temporary files

- PR: #93, on thuongtin/apksim
- Why: each run of the quick checks left about 40 folders and links in `$TMPDIR`: the Java checks end with `System.exit`,
  so nothing after it ran, and several Python checks never removed what `mkdtemp` gave them. A Mac that ran them for two
  days had 3,400 entries, 180 MB.
- Behavior to keep:
  - A script that starts a Java `*Check` which makes temporary files gives it a folder of its own with
    `-Djava.io.tmpdir=`, and removes the folder when it ends, passed or failed. `scripts/java-check.sh` does it, and ends the
    JVM when the script is told to stop.
  - A shell script removes what `mktemp` gave it in an `EXIT` trap, and never does `cd "$(mktemp -d)"`: when `mktemp` fails,
    that is the current folder, and the trap removes it.
  - A Python script removes the temporary files it makes. One that stays, in either language, says why on that line:
    `# temp: REASON`.
  - A check that did not pass keeps its log and pictures and names their folder: `scripts/check_folder.py` for six Python
    checks, the traps of `target-gate-check.sh`, `surfacewatch-check.sh` and `multiapp-check.sh`. Those three go by a
    variable their last line sets, not by `$?`, which can be 0 in a trap after a signal.
  - `standin-adb.sh` makes its folder only where the folder above it exists: a device watchdog can outlive its check.
  - `check-state-folders.sh` and `check-sandbox-writes.sh` remove the launcher's `apksim-rt-*` links to their stand-in
    installs, and no others.
- Not done: what is already in a Mac's `$TMPDIR` stays there. Scripts in folders below `scripts/` are not read, and
  `check-temp-files.py` follows no control flow (its docstring lists what it does not see: `$T` given another value
  after `java-check.sh`, `rm -f` of a folder, a `java_check` with a `-Djava.io.tmpdir` of its own, a java in a
  variable). The scripts that do not use `java-check.sh` still leave a running JVM to finish by itself when only the
  script's PID is killed.
- Touches:
  - Upstream files changed:
    - `scripts/run-quick-checks.py`
    - `scripts/build-native.sh`, `scripts/check-app-environment.sh`, `scripts/check-control-auth.sh`,
      `scripts/check-crash.sh`, `scripts/check-device-proxy.sh`, `scripts/check-download-auth.sh`,
      `scripts/check-h2-tunnel.sh`, `scripts/check-journey.sh`, `scripts/check-media-probe.sh`,
      `scripts/check-net-fetch.sh`, `scripts/check-net-tap.sh`, `scripts/check-no-network.sh`,
      `scripts/check-range-reuse.sh`, `scripts/check-replay-match.sh`, `scripts/check-sandbox-writes.sh`,
      `scripts/check-secrets.sh`, `scripts/check-simkeystore.sh`, `scripts/check-skins.sh`,
      `scripts/check-state-folders.sh`, `scripts/check-train-status.sh`, `scripts/check-ttl.sh`,
      `scripts/check-use.sh`, `scripts/ci-load-image.sh`, `scripts/data-slot-check.sh`, `scripts/finder.sh`,
      `scripts/job-check.sh`, `scripts/multiapp-check.sh`, `scripts/standin-adb.sh`, `scripts/surfacewatch-check.sh`,
      `scripts/target-gate-check.sh`
    - `scripts/beam-device-session-check.py`, `scripts/bundle-index-check.py`, `scripts/class-cache-key-check.py`,
      `scripts/compare-check.py`, `scripts/coverage-diff-check.py`, `scripts/crawl-diff-seed-check.py`,
      `scripts/crawl-freeze-check.py`, `scripts/crawl-ids-check.py`, `scripts/crawl-replay-check.py`,
      `scripts/crawl-select-check.py`, `scripts/device-profile-json-check.py`,
      `scripts/display-size-check.py`, `scripts/inspector-check.py`,
      `scripts/mcp-check.py`, `scripts/native-gl-check.py`, `scripts/restart-check.py`,
      `scripts/skin-check.py`, `scripts/skin-window-check.py`, `scripts/startup-gate.py`,
      `scripts/still-frame-check.py`, `scripts/stream-bars-check.py`, `scripts/suites-check.py`,
      `scripts/test-window-check.py`, `scripts/window-lock-check.py`
    - `scripts/check-launch-locale.sh`, `scripts/key-back-check.sh` (upstream 701b4e72 brought a second `EXIT` trap in each,
      which replaced the one that removes its folder)
    - `docs/internals/scripts-docs-ci.md`
  - New files of the fork: `scripts/check-temp-files.py`, `scripts/java-check.sh`, `scripts/check_folder.py`,
    `scripts/check-folder-check.py`; and two that other entries added, held to the same rules here:
    `scripts/check-stop-standbys.sh`, `scripts/check-native-libs.sh`
- Proof:

  ```bash
  python3 scripts/check-temp-files.py --self-test
  python3 scripts/check-temp-files.py
  python3 scripts/check-folder-check.py
  ```

- On upstream sync: keep.
- Depends on: `stop-standbys-by-name.md` and `native-library-entry-names.md`, for those two scripts only.
