# Checks that remove their temporary files

- PR: #90, on thuongtin/apksim
- Why: each run of the quick checks left about 40 folders and links in `$TMPDIR`: the Java checks end with `System.exit`,
  so nothing after it ran, and several Python checks never removed what `mkdtemp` gave them. A Mac that ran them for two
  days had 3,400 entries, 180 MB.
- Behavior to keep:
  - A script that starts a Java `*Check` which makes temporary files gives it a folder of its own with
    `-Djava.io.tmpdir=`, and removes the folder when it ends, passed or failed.
  - A Python script removes the temporary files it makes, or says on that line why they stay: `# temp: REASON`.
  - `standin-adb.sh` makes its folder only where the folder above it exists: a device watchdog can outlive its check.
  - `check-state-folders.sh` removes the launcher's `apksim-rt-*` links to its stand-in installs, and no other.
- Not done: what is already in a Mac's `$TMPDIR` stays there. Scripts in folders below `scripts/` are not read.
- Touches:
  - Upstream files changed:
    - `scripts/run-quick-checks.py`
    - `scripts/check-control-auth.sh`, `scripts/check-device-proxy.sh`, `scripts/check-download-auth.sh`,
      `scripts/check-h2-tunnel.sh`, `scripts/check-journey.sh`, `scripts/check-net-fetch.sh`, `scripts/check-net-tap.sh`,
      `scripts/check-state-folders.sh`, `scripts/check-ttl.sh`, `scripts/standin-adb.sh`
    - `scripts/beam-device-session-check.py`, `scripts/bundle-index-check.py`, `scripts/compare-check.py`,
      `scripts/coverage-diff-check.py`, `scripts/crawl-diff-seed-check.py`, `scripts/crawl-freeze-check.py`,
      `scripts/crawl-ids-check.py`, `scripts/crawl-replay-check.py`, `scripts/crawl-select-check.py`,
      `scripts/device-profile-json-check.py`, `scripts/display-size-check.py`, `scripts/inspector-check.py`,
      `scripts/mcp-check.py`, `scripts/native-gl-check.py`, `scripts/restart-check.py`, `scripts/skin-check.py`,
      `scripts/skin-window-check.py`, `scripts/startup-gate.py`, `scripts/still-frame-check.py`,
      `scripts/stream-bars-check.py`, `scripts/suites-check.py`, `scripts/test-window-check.py`,
      `scripts/window-lock-check.py`
    - `docs/internals/scripts-docs-ci.md`
  - New files of the fork: `scripts/check-temp-files.py`
- Proof:

  ```bash
  python3 scripts/check-temp-files.py --self-test
  python3 scripts/check-temp-files.py
  ```

- On upstream sync: keep.
- Depends on: none.
