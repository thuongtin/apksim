# An app gets macOS to run or open nothing outside its sandbox

- PR: #156, on thuongtin/apksim
- Why: the launcher's profile allowed every operation it did not name, so an app could have macOS start a program for it
  outside the sandbox.
- Behavior to keep:
  - every app's profile refuses LaunchServices, Apple events, launchd jobs and LaunchServices' registration service
  - apksim's own links and `reveal` go through `apksim-open`, which takes web and mail links and the instance's own
    screenshots folder, and nothing else; neither under `--no-network` nor for a beamed app
  - what runs inside an app's sandbox and opens something on the Mac (links, `reveal`, the experimental Google sign-in)
    goes through `DeviceControls.handToMac`, never `/usr/bin/open` or LaunchServices, which do nothing there; commands
    that run outside it (`apksim trace`, the manager app) still use them
  - nothing waits for the helper on the main thread, and a refusal is said with the helper's own reason
  - a beamed instance answers `reveal` with `error: reveal is unavailable in Beam`, without starting the helper
- Touches:
  - Upstream files changed:
    - `apksim`: the sandbox profile
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: `openOnHost`, `handToMac`, `reveal`
    - `runtime/src/main/java/dev/apksim/Host.java`: `answer` (`reveal` is answered later)
    - `experimental/google-sign-in/src/main/java/dev/apksim/SignInFlow.java`: `openOnMac`
    - `scripts/build-native.sh`, `scripts/build-native-check.py`, `scripts/check-no-network.sh`, `scripts/package-release.sh`, `scripts/check-temp-cleanup.py`
    - `.github/workflows/startup-gate.yml`: two steps; `.github/workflows/release.yml`: one
  - New files of the fork:
    - `native/open.m`
    - `scripts/check-sandbox-open.sh`, `scripts/check-mac-handoff.py`
- Proof: `scripts/check-sandbox-open.sh`, `scripts/check-sandbox-writes.sh`, `scripts/check-mac-handoff.py` and
  `python3 scripts/beam-check.py --only sandbox <test APK>`
- On upstream sync: a new upstream feature that opens something on the Mac goes through `apksim-open` or runs outside the
  app's process; do not take `(deny lsopen)` out of the base profile for it. The beam profile starts only the launcher's
  own programs (upstream's #1646), so what `check-sandbox-open.sh` runs in it goes through its stand-in JVM, not an
  interpreter.
