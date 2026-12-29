# Bring in upstream through f1838f079, with the serial still refused to an app on ART

- PR: #169, on thuongtin/apksim
- Why: upstream's 6 commits give the opt-in ART engine device services, instrumentation options and graphics on a Mac,
  let a beamed app run `androidx.javascriptengine` again, put clipped accessibility bounds the right way round, follow
  up on notifications, fix a load commit in the Linux `WebView`, and let a plugin bring a watch face runtime. ART now
  takes `--serial` and would have given it to the app, which the fork does not (`device-values.md`).
- Behavior to keep:
  - On ART too an app is refused the serial, with `--serial` as well: `Build.getSerial()` throws a `SecurityException`,
    `Build.SERIAL` is the serial only for an app that targets less than 28, and the app's system properties do not have
    it. The shell's `getprop ro.serialno` has it.
  - ART stays opt-in (`upstream-9ea1631bc.md`). The default engine's device identity keeps its one path
    (`device-identity.md`): upstream's new `art/DeviceIdentity.java` holds only what an ART launch declares.
  - The tests ART runs itself get the names `--env` passed, as the app does (`AdbTests`, `-Dapksim.env.given`).
  - A beamed app runs `JavaScriptSandbox`, as upstream's #1674 does. The limit that `upstream-1aeb571f4.md` recorded is
    gone, with the fork's expectation of a refusal in `scripts/jsengine-check.py`.
- Touches:
  - Upstream files changed:
    - `art/src/dev/apksim/art/AndroidContext.java`: `Build.SERIAL` and `getSerial`
    - `art/src/dev/apksim/art/BuildProperties.java`, `DeviceIdentity.java`: the app's properties have no serial
    - `art/src/dev/apksim/art/AdbShell.java`: `getprop`'s serial
    - `art/src/dev/apksim/art/AdbTests.java`: the names `--env` passed
    - `art/test/dev/apksim/art/BuildPropertiesTest.java`, `DeviceStateTest.java`
    - `scripts/art-guest-check.py`, `scripts/art-adb-install.py`, `scripts/art-automation-check.py`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DeviceIdentityTest.kt`
    - `scripts/jsengine-check.py`: upstream's, with the fork's `check_folder`
    - `docs/art.md`, `.claude/rules/runtime.md`, `docs/internals/adb.md`, `docs/internals/control-commands.md`,
      `docs/internals/webview.md`, `website/pages/limitations.md`
  - New files of the fork: none
- Proof: after `scripts/build.sh`, `scripts/build-art.sh` and `scripts/train.sh`, `python3 scripts/art-check.py`,
  `python3 scripts/art-guest-check.py`, `python3 scripts/jsengine-check.py`, `python3 scripts/beam-check.py APK --only sandbox`,
  `scripts/check-engine-default.sh`, `python3 scripts/run-quick-checks.py -j 4` and the app suite
  (`scripts/instrument.py`). With the sample built (`testapks/composeapp`),
  `python3 scripts/art-adb-install.py --compose-apks testapks/composeapp/app/build/outputs/apk`.
- On upstream sync: a new way for ART to tell an app the serial is refused the same way, unless the owner decides
  otherwise. `adb shell` keeps it.
- Depends on: `upstream-9ea1631bc.md`, `device-values.md`, `device-identity.md`, `upstream-1aeb571f4.md`.
