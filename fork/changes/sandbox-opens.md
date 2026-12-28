# An app gets macOS to run or open nothing outside its sandbox

- PR: #156, on thuongtin/apksim
- Why: the launcher's profile allowed every operation it did not name, so an app could have macOS start a program for it
  outside the sandbox.
- Behavior to keep:
  - every app's profile refuses LaunchServices, Apple events, launchd jobs and LaunchServices' registration service
  - apksim's own links and `reveal` go through `apksim-open`, which takes web and mail links and the instance's own
    screenshots folder, and nothing else; neither under `--no-network` nor for a beamed app
  - nothing else in the runtime calls `/usr/bin/open` or LaunchServices from inside the sandbox
- Touches:
  - Upstream files changed:
    - `apksim`: the sandbox profile
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: `openOnHost`, `reveal`
    - `scripts/build-native.sh`, `scripts/build-native-check.py`, `scripts/check-no-network.sh`, `scripts/package-release.sh`, `scripts/check-temp-cleanup.py`
    - `.github/workflows/startup-gate.yml`, `.github/workflows/release.yml`: one step each
  - New files of the fork:
    - `native/open.m`
    - `scripts/check-sandbox-open.sh`
- Proof: `scripts/check-sandbox-open.sh` and `scripts/check-sandbox-writes.sh`
- On upstream sync: a new upstream feature that opens something on the Mac goes through `apksim-open` or runs outside the
  app's process; do not take `(deny lsopen)` out of the base profile for it.
