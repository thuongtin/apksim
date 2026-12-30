# Bring in upstream through 96cb7a050, with download headers and the ART engine's environment as the fork keeps them

- PR: #174, on thuongtin/apksim
- Why: upstream's 6 commits add `apksim smoke` and `apksim layout`, `--header` values through a 0600 file, frame and
  origin checks for the page bridge in `native/webview.m`, and give the opt-in ART engine its own HTTP and HAR,
  media, JobScheduler, device profiles and skins. The fork filters the ART JVM's environment, keeps `--env` values off
  command lines and refuses some things upstream allows, and each had to be fitted to the new code.
- Behavior to keep:
  - The download header file is gone after a launch that stops before an engine takes it, after the ART engine has
    read it, and before droidsim starts, which has no use for it. Neither `--header` nor its value is on the command
    line of any engine.
  - `APKSIM_PROFILE_NO_DEVICE` passes the fork's environment filter into the ART JVM, so that the default device
    profile does not override `--skin`.
  - On ART, a device profile gives the build, features and permissions from the same file as on the default engine,
    `--device` still sets the screen only, and `Build.getSerial()` is refused as before.
  - ART's `getprop` answers the simulated serial among its defaults, so `setprop` treats it as set.
  - On ART, `mmap` with `MAP_FIXED` writes the dirty pages of the shared file mappings it replaces to their files
    first, as `munmap` does, so the writes are not lost.
  - `apksim smoke` and `apksim layout` refuse `--engine`, and are in the release package and `docker/scripts.list`.
- Touches:
  - Upstream files changed:
    - `apksim`: the `smoke` and `layout` subcommands, the header file's trap and argument stripping, the ART branch,
      the droidsim branch
    - `art/src/dev/apksim/art/Main.java`: the header file is deleted once read
    - `art/src/dev/apksim/art/DeviceIdentity.java`, `AndroidContext.java`, `KitNatives.java`, `AdbShell.java`,
      `ArmLibc.java`: both sides' code
    - `art/src/dev/apksim/art/GuestMemory.java`: the flush before `MAP_FIXED` replaces a mapping, and its case in
      `art/test/dev/apksim/art/NativeParityTest.java`
    - `scripts/art-sandbox.sh`: the sandbox's rules for both sides, and the trap that removes the header file
    - `scripts/art-check.py`, `scripts/ci-changes.sh`, `scripts/package-release.sh`, `docker/scripts.list`,
      `docs/art.md`
    - `scripts/smoke.py`: the report folder's line says it stays (`# temp:`), for the fork's temporary files check
  - New files of the fork: none
- Proof: after `scripts/build.sh`, `scripts/build-native.sh`, `scripts/build-art.sh` and `scripts/train.sh`,
  `scripts/check-engine-default.sh`, `python3 scripts/art-check.py` (JDK 24), `python3 scripts/run-quick-checks.py -j 4`
  and the app suite (`scripts/instrument.py`).
- On upstream sync: keep the header file's cleanup until upstream removes the file on every path itself.
- Depends on: `upstream-90d41abd2.md`, `app-environment.md`, `simulated-phone-identity.md`, `device-values.md`.

One limit, the same before this sync and on the default engine: the ART engine's Java sockets and HTTP do not ask for
the app's `INTERNET` permission; its native sockets and `WebView` pages do.
