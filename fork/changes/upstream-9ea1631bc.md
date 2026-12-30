# Bring in upstream through 9ea1631bc with its opt-in ART engine, keeping the default engine the default

- PR: #163, on thuongtin/apksim
- Why: upstream's one commit adds a second engine (`--engine art`) that does not run in apksim's sandbox and does not
  take most of the fork's options, adds a `DeviceProfile` class where the fork already had one of that name, and changes
  code the default engine shares.
- Behavior to keep:
  - Only an explicit `--engine art` runs the ART interpreter: on the command line, or in a named saved config that a
    launch picks with `--config`. Not a saved default, not an environment variable, not `apksim instance`, not the
    manager app, not opening a file from Finder. The manager does not offer it.
  - Each ART launch says on stderr that the engine is experimental and where it runs: in its own sandbox, not apksim's
    (a Mac, since upstream's #1650), or outside any sandbox (elsewhere, or a typed `--no-sandbox`); with `--device` it says that
    only the screen is set; with `APKSIM_BROWSER_PROXY` it says the variable is ignored. The fork's options that the
    engine does not have (`--data-slot`, `--phone`, `--no-sim` and the others) are refused, not dropped.
  - `--env` and `APKSIM_PASS_ENV` work on ART: the app gets what they pass, over ART's own Android environment, in
    `System.getenv`, `Os`, `ProcessBuilder`, native `getenv`/`environ` and `am instrument` over `--adb`. Nothing else of
    the shell reaches it, and `ANDROID_ROOT`, `ANDROID_DATA` and `ANDROID_STORAGE` stay Android's.
  - An ART engine's JVM gets the shell's variables by the same rule as the default engine's (`filter_app_env`), plus the
    names its own code reads.
  - `DeviceProfile` is upstream's record of a display, used by both engines, and holds the fork's values: whole dpi, the
    Galaxy A56 at 450 dpi and 1080x2340 px. What a named device says it is stays with the fork's class, renamed to
    `DeviceFigures`.
  - `dex/DexFile.java` compiles without `ClassTranslator` (`scripts/build-art.sh` builds it alone), so it has its own
    `VIS_SYSTEM`, and has both the fork's `declared` and upstream's `typeNames` and `namedClasses`.
  - `scripts/build-art-elf.sh` compiles `native/opensles.c` and `native/sensors.c`, which the fork's `libjnigraphics`
    and `bionic_linux.c` need under `-z defs`.
  - `native/linux/jnibridge_linux.c` installs the fork's table only in the default engine (`APKSIM_STANDALONE_ART`
    leaves it out).
  - Nothing automatic checks the two items above: no CI job and no check builds `scripts/build-art-elf.sh`. Look at
    both by hand at every sync.
  - The ART class archive is dumped in a subshell with its own EXIT trap, so a launch cut short leaves no temporary
    folder in the cache.
  - ART's software GL answers `glGetShaderSource`. The fork's replaced-class fixture asks it, and without it the GL
    thread ends with no message while the main thread waits for it for ever, so `art-check.py` hangs.
  - `art-check.py` expects the fork's `GlActivity` facts. Two of them are false on ART, which has no OpenGL ES 1 and
    leaves a GL error set; the default engine answers true (`replaced-class-check.sh`).
- Touches:
  - Upstream files changed:
    - `apksim`: help, the subcommands that refuse `--engine`, the `--engine` check, the sandbox profile, the ART launch
    - `runtime/src/main/java/dev/apksim/DeviceProfile.java`: the fork's device values
    - `runtime/src/main/java/dev/apksim/Device.java`: the presets come from `DeviceProfile`, then the device catalogue
    - `runtime/src/main/java/dev/apksim/dex/DexFile.java`, `runtime/src/main/java/dev/apksim/video/Mp4Writer.java`
    - `native/linux/jnibridge_linux.c`, `scripts/build-art-elf.sh`
    - `scripts/art-jdk.sh`: the class archive's temporary folder
    - `scripts/art-sandbox-check.py`: a refusal of the sandbox comes after the launch's warning on stderr, and its probes
      reach the engine through `APKSIM_PASS_ENV`
    - `art/src/dev/apksim/art/SoftwareTriangles.java`: `glGetShaderSource`
    - `art/src/dev/apksim/art/GuestSystem.java`, `ArmLibc.java`, `Main.java`, `AdbTests.java`: the variables the launch
      passed (`apksim.env.given`)
    - `scripts/art-automation-check.py`, `scripts/art-adb-install.py`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/OsEnvTest.kt`: their checks
    - `scripts/art-check.py`: what the fork's `GlActivity` says on ART
    - `scripts/run-quick-checks.py`, `scripts/package-release.sh`, `scripts/ci-changes.sh`,
      `scripts/ci-changes-check.sh`, `scripts/launch-options.tsv`
    - `testapks/process-fixture/process-fixture.apk`: built again from the merged source
    - `docs/art.md`, `docs/saved-options.md`, `docs/internals/scripts-docs-ci.md`, `docs/internals/test-app.md`,
      `docs/internals/adb.md`, `docs/internals/launch.md`
  - New files of the fork:
    - `scripts/check-engine-default.sh`
- Proof: after `scripts/build.sh`, `scripts/build-art.sh` and `scripts/train.sh`,
  `scripts/check-engine-default.sh`, `python3 scripts/check-device-identity.py`, `python3 scripts/instance-check.py`,
  `python3 scripts/check-launch-options.py`, `python3 scripts/check-temp-files.py`,
  `python3 scripts/art-check.py`, `python3 scripts/run-quick-checks.py -j 4`. With the sample built
  (`testapks/composeapp`: `:app:assembleDebug :app:assembleDebugAndroidTest`) and `ANDROID_HOME` set,
  `python3 scripts/art-automation-check.py --compose-apks testapks/composeapp/app/build/outputs/apk --allow-native` and
  `python3 scripts/art-adb-install.py --compose-apks testapks/composeapp/app/build/outputs/apk`.
  `scripts/build-art-elf.sh` needs Linux, and no CI job builds it.
- On upstream sync: when upstream adds a way to choose an engine (an instance's, the manager's, a saved default),
  `check-engine-default.sh` must still pass, or the change is the owner's call. A device value goes into
  `DeviceProfile` (the screen) or `DeviceFigures` and `devices.tsv` (who the device is).
- Depends on: `app-environment.md`, `checks-temp-files.md`, `constructor-reads.md`, `device-identity.md`, `instance-command.md`.
