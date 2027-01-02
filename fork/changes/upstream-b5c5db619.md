# Bring in upstream through b5c5db619, with the device, the environment and the network as the fork keeps them

- PR: #186, on thuongtin/apksim
- Why: upstream's 69 commits add headsets, AI glasses and cars, a widget home screen, a legacy camera, a simulated
  microphone feed, system service plugins, session branching in MCP, and more of the ART engine. The fork had changed
  many of the same places.
- Behavior to keep:
  - Every value an app reads about the device still comes from the fork's table, the new `xr` and `glasses` kinds
    included (`devices.tsv` rows `+apksim-xr` and `+apksim-glasses`). A named device's display density is rounded as a
    device rounds it.
  - The commands an app runs are the fork's simulated shell on the default engine: upstream's `AppPrograms` runs host
    programs and is not used. `printenv` and `nice` are the fork's own in it. On ART upstream's `GuestProgram` answers in
    memory, with the device's environment and what `--env` passed.
  - A permission asked for before the app has an `Application` (install-time grants) does not call `getApplication()`:
    upstream's `platformPermission` takes the target SDK from the bound package.
  - The same holds for what an app may ask from `attachBaseContext` (shared libraries, MIME groups, launch intent
    senders): `ShadowSimPackageManager` reads `RuntimeEnvironment.application` and the bound package, not
    `getApplication()` (`SharedLibrariesTest`).
  - MIME groups are each app's own in `os --shared-jvm`: upstream keeps one set for the process, read from the primary
    app (`shared-jvm-check.py --isolation`).
  - On ART `HttpURLConnection` says `http.agent` through upstream's `JdkHttp` as well, and none is set on a connection
    that names its own.
  - `scripts/art-guest-check.py` names `criticalNativesOfManyArgumentsAreCalled`: the fork passes as many arguments as
    a method can have, so upstream's refusal test is not here.
  - The app's `PATH` is the device's, defined once (`OsEnv.PATH`) for `getenv` and for the programs it runs; one the
    launch passed with `--env` stays as written. Upstream writes the device's over a passed one.
  - `apksim instance` takes `--device xr` and `glasses`, as the launcher does, and the manager app lists both.
  - ART still runs only by an explicit `--engine art`. Upstream now takes it on `serve` and `os` too, and so does the
    fork: on their command line, or on a serve catalog's line. A URL add cannot choose it (upstream lets one) on a server
    started without `--engine art`.
  - `micwatch` feeds the fork's clock-paced `MediaRecorder`: how far to stop short of a program's sound is asked about
    the frames about to be read, as the recorder's clock can run ahead of real time. Upstream's recorder reads as the
    sound arrives instead. With no bit rate set it stays at Android's 12200 bit/s, where AAC overshoots, so
    `mic-check.py` takes a peak up to 16000 (Linux's FFmpeg encoder reached 14545).
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Microphone.java`: `Capture.behindUs`; `video/RecorderSound.java`,
      `ShadowSimMediaRecorder.java`, `scripts/mic-check.py`
    - `runtime/src/main/java/dev/apksim/serve/Serve.java`: the refusal of `--engine art` in a URL add
    - `scripts/check-engine-default.sh`, `docs/serve.md`
    - `runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`: `boundTargetSdk`, `bound`, `context`,
      `mimeGroups`
    - `runtime/src/main/java/dev/apksim/MimeGroups.java`, `scripts/shared-jvm-check.py`,
      `scripts/shared-jvm/isolation/AndroidManifest.xml` and `IsolationApp.java`
    - `runtime/src/main/java/dev/apksim/AppWidgets.java`, `runtime/src/main/java/dev/apksim/video/ShadowSimMediaRecorder.java`: the field, not
      `getApplication()`
    - `testapks/composeapp`: `ComposeApp.askedEarly`, `SharedLibrariesTest`
    - `runtime/src/main/java/dev/apksim/AppExec.java`, `AppPrograms.java`: `printenv`, `nice`, one `PATH`
    - `runtime/src/main/java/dev/apksim/OsEnv.java`: a passed `PATH`
    - `art/src/dev/apksim/art/GuestSystem.java`: `/apex/com.android.virt/bin` in `PATH`
    - `scripts/instance.py`: `xr`, `glasses`; the same in `manager/Sources/ManagerCore/Model.swift` and `Catalog.swift`
    - `runtime/src/main/java/dev/apksim/Device.java`, `runtime/src/main/resources/dev/apksim/devices.tsv`: density rounding, the new kinds
    - `art/src/dev/apksim/art/JdkHttp.java`, `GuestNet.java`: the agent
    - `art/src/runtime-sources.args`: `DeviceTable.java`
    - `scripts/art-guest-check.py`, `scripts/bench.py`, `scripts/check-device-identity.py`, `scripts/ci-changes.sh`
- Proof: after `scripts/build.sh`, `scripts/build-native.sh`, `scripts/build-art.sh` and `scripts/train.sh`,
  `scripts/check-device-identity.py`, `scripts/app-exec-check.py`, `scripts/check-engine-default.sh`,
  `python3 scripts/art-check.py` (JDK 24), `python3 scripts/art-guest-check.py`,
  `python3 scripts/run-quick-checks.py -j 4` and the app suite (`scripts/instrument.py`).
- On upstream sync: drop these when upstream no longer asks for the `Application` there.
- Depends on: `upstream-11a10eb05.md`, `app-exec-simulated.md`, `device-identity.md`, `default-device.md`.
