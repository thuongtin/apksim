# Bring in upstream through 90d41abd2, with activities in their processes beside the fork's launch by name

- PR: #170, on thuongtin/apksim
- Why: upstream's 12 commits run an activity in the process it declares (`--processes declared`), keep a `Parcel` as
  bytes, let a plugin draw tiles, show a watch face as the watch's own, hide a closed `details` in a WebView tree and
  give the opt-in ART engine biometrics, codecs, a camera and online WebView pages. The stand-in for an activity of
  another process has to fit the fork's launch by component name, and ART's online pages go past a browser proxy that
  the default engine never lets a page past.
- Behavior to keep:
  - An activity still starts by its component name, so an alias opens its target under the alias's name. An activity
    that runs in another process has the name of the activity it stands for in the activity stack, `dumpsys`, the
    control commands, the agent events and the view tree, not `dev.apksim.AwayActivity`.
  - The permissions of an app's other processes go to them from `AppProcesses.initialPermissions()`, once.
  - `--env` values reach an app's other processes in the environment, never on a command line.
  - On ART, `--webview on` is refused while `APKSIM_BROWSER_PROXY` is set, unless `--no-network` is too: no page goes
    past a proxy. Without `--webview on` the launch says that the variable is ignored, as before.
  - `scripts/app-processes-check.sh` asks that every process see both `--peer` companions in a launch of its own: with
    `--peer` an app is one beside others, as under `apksim os`, and does not bring its own task to the front, which
    upstream's step of the same script checks.
  - On ART, `video-bitrate` on a running H.264 encoder of an average bit rate opens a new session at a key frame,
    with the parameter sets in front of a key frame that differs from the output format, as `SimEncoder` does. The
    fork's `nativeSetBitrate` refuses such a change in place (`recorder-tracks-avc.md`), which upstream's encoder
    for ART does not expect.
  - Without `--processes declared`, `--plugin`, `--launcher` or `--engine art`, nothing of these features runs.
- Touches:
  - Upstream files changed:
    - `apksim`: help for `--webview`, the ART branch's check of `APKSIM_BROWSER_PROXY`
    - `runtime/src/main/java/dev/apksim/AwayActivity.java`: `componentOf`, the name of what a controller stands for
    - `runtime/src/main/java/dev/apksim/Host.java`, `DeviceControls.java`, `Dumpsys.java`: they ask `componentOf` or
      `focusedComponent`, and `Host.start` launches `AwayActivity` through `ActivityController.launch(name, intent)`
    - `runtime/src/main/java/dev/apksim/TestActivities.java`: `componentClassName` of a stand-in
    - `runtime/src/main/java/org/robolectric/android/controller/ActivityController.java`: it makes an `AwayActivity`
    - `runtime/src/main/java/dev/apksim/AgentEvents.java`, `ViewTree.java`: the fork's names kept
    - `runtime/src/main/java/dev/apksim/InstallState.java`: no second grant of permissions to the other processes
    - `runtime/src/main/java/dev/apksim/AppProcesses.java`: both sides' shared names and fields
    - `runtime/src/main/java/dev/apksim/dex/DexFile.java`: the fork's `declared` and `javaPackages`, upstream's
      `typeIndex`
    - `art/src/dev/apksim/video/MacCodecs.java`: `Avc.parameters` and the parameter sets of its key frames
    - `scripts/app-processes-check.sh`, `scripts/art-processes-check.py`, `scripts/ci-changes.sh`
    - `scripts/art-sandbox-check.py`: a plugin property through `--jvm` is refused here (`plugin-only-by-name.md`),
      so the check asks for the refusal instead of passing it to a launch. It also reads the sandbox's refusals past
      the fork's warning on stderr, and passes its probes through `APKSIM_PASS_ENV` (`upstream-9ea1631bc.md`)
    - `testapks/loader-fixture/loaderfixture.c`, `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so`,
      `testapks/composeapp/app/src/main/jniLibs/x86_64/libloaderfixture.so`: the libraries built again from the source
    - `testapks/process-fixture/process-fixture.apk`, `testapks/process-fixture/src/dev/apksim/processes/App.java`,
      `testapks/process-fixture/src/dev/apksim/processes/MainActivity.java`: built again from both sides
    - `docs/art.md`, `docs/internals/webview.md`, `README.md`, `website/pages/limitations.md`
  - New files of the fork: none
- Proof: after `scripts/build.sh`, `scripts/build-native.sh`, `scripts/build-art.sh` and `scripts/train.sh`,
  `scripts/app-processes-check.sh`, `scripts/check-engine-default.sh`, `scripts/native-loader-check.sh`,
  `python3 scripts/art-check.py`, `python3 scripts/art-processes-check.py`, `python3 scripts/art-sandbox-check.py` (JDK 24),
  `python3 scripts/health-store-check.py APK`, `python3 scripts/run-quick-checks.py -j 4` and the app suite
  (`scripts/instrument.py`).
- On upstream sync: a new place that asks an activity controller for its class or component name asks
  `AwayActivity.componentOf` (or `TestActivities.componentClassName` for the activity). The ART refusal may go when
  upstream's ART pages go through `APKSIM_BROWSER_PROXY`.
- Depends on: `upstream-9ea1631bc.md`, `webview-engine.md`, `declared-process-slot.md`, `app-environment.md`,
  `activity-by-component-name.md`, `recorder-tracks-avc.md`, `plugin-only-by-name.md`.

Two limits that came with upstream and the fork does not change: with `--processes declared`, what a process other
than the default one writes to cookies or to Health Connect ends with it, so a `WebView` sign-in in an activity of
such a process is not kept (docs/internals/app-processes.md, "Not done"). The health store is now version 3; an apksim
from before this sync reads it as unknown and starts with an empty one.
