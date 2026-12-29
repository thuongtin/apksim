# Bring in upstream through 1aeb571f4 with one device identity and write-once system properties

- PR: #166, on thuongtin/apksim
- Why: upstream's 15 commits add `--prop` and a `setprop` that reaches native code and lasts through a maestro run, seed
  the ABI properties and `VMRuntime`'s instruction set before the app's `Application`, answer HiddenApiBypass in Java,
  keep a beamed app's links in its tab, time React Native's renamed clock wrapper, handle `MediaPlayer` speed, and
  harden the opt-in ART engine, where the fork had changed the same code.
- Behavior to keep:
  - One path gives the device its identity (`DeviceIdentity`, `device-identity.md`), and an instance made before the
    upgrade keeps its serial number, `ANDROID_ID`, model and fingerprint. Upstream's ABI and instruction set values come
    through the fork's `ShadowSimVMRuntime`: upstream's nested copy in `NativeMemory` is not there.
  - `--prop` and `setprop` belong to one instance, and Java and native code read the same value. The simulated phone's
    keys (`gsm.*`, `persist.radio.*`) are refused by both (one rule, `PropSpec.ofPhone`), also by `maestro.py` while no app process runs, and a `ro.*` property that has a value keeps it.
  - A link from an ordinary window goes where it did: the instance's own browser, else the Mac's. A tab (serve, Beam)
    takes upstream's hand-over.
  - ART stays opt-in (`upstream-9ea1631bc.md`), and its refusals are as before. Upstream's ART now takes
    `--processes declared` with `--instrument`.
  - Known limit, from upstream's #1646: a beamed instance has no `JavaScriptSandbox`. Its sandbox starts only the
    launcher's own programs, and `apksim-jsengine` is not one. The bind is refused at once, with no hang or crash. The
    sync does not widen the sandbox, and `scripts/jsengine-check.py` expects the refusal in its beamed case
    (`docs/internals/webview.md`).
  - A list of installed packages has both the fork's signers and upstream's left-out permission groups (`withoutGids`),
    cleared only on a copy: the stored record keeps them for a later `GET_GIDS` (`InstalledPackagesTest`).
  - `scripts/prop-check.py` finds its standby by the key the launcher uses, which names the state folder when it is not
    the install's `work/`.
  - `scripts/class-cache-fill-check.sh` cuts the pack of the DEX file that defines `HomeScreenTest`, not the pack that
    sorts first by name: with this sync's test APK that was a DEX file the run never loads from, and the check failed.
  - `scripts/check-sandbox-open.sh` (the fork's) asks what its sandbox allows from its stand-in JVM, not from
    `/usr/bin/python3`, which upstream's beam profile no longer starts.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/AdbShell.java`
    - `runtime/src/main/java/dev/apksim/PropSpec.java`
    - `runtime/src/main/java/dev/apksim/DeviceIdentity.java`
    - `runtime/src/main/java/dev/apksim/SimRunner.java`
    - `runtime/src/main/java/dev/apksim/AppCallbacks.java`
    - `runtime/src/main/java/dev/apksim/NativeMemory.java`
    - `runtime/src/main/java/dev/apksim/ShadowSimVMRuntime.java`
    - `runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`
    - `runtime/src/main/java/dev/apksim/PortableRuntimeRegistry.java`
    - `runtime/src/main/java/dev/apksim/AppClasses.java`
    - `runtime/src/main/java/dev/apksim/ExternalBinders.java`
    - `runtime/src/main/java/dev/apksim/dex/ClassTranslator.java`
    - `runtime/src/main/java/dev/apksim/dex/Hierarchy.java`
    - `runtime/src/main/java/dev/apksim/dex/TranslatorCheck.java`
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`
    - `runtime/src/main/java/dev/apksim/HostLinks.java`
    - `art/src/dev/apksim/art/Main.java`, `scripts/art-sandbox.sh`
    - `apksim`, `native/bionic_common.c`, `native/linux/bionic_linux.c`, `native/elfloader.h`, `native/native_census.h`
    - `scripts/maestro.py`, `scripts/maestro-link-check.py`
    - `scripts/prop-check.py`, `scripts/subsystem-audit.py`, `scripts/ci-changes.sh`, `scripts/ci-changes-check.sh`,
      `scripts/check-launch-config.sh`, `scripts/native-loader-check.sh`, `scripts/native-census.tsv`
    - `scripts/class-cache-fill-check.sh`, `scripts/check-sandbox-open.sh`
    - `testapks/loader-fixture/build.sh` and its libraries, `testapks/translator-fixture`'s two DEX files,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DeviceIdentityTest.kt`
    - `scripts/jsengine-check.py`, `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/JavaScriptSandboxTest.kt`
  - New files of the fork: none
- Proof: `python3 scripts/run-quick-checks.py -j 4`, `python3 scripts/prop-check.py APK`, `scripts/check-device-abi.sh`,
  `scripts/check-host-links.sh`, `scripts/native-loader-check.sh`, `scripts/check-translator.sh`,
  `python3 scripts/jsengine-check.py`,
  `python3 scripts/maestro-link-check.py`, the app suite (`scripts/instrument.py`). Identity and data kept: instances made at 1b60e62cf give the same identity values, and
  preferences, a database, cookies, `localStorage` and a Keystore key open, back up and restore (checked by hand).
- On upstream sync: a new writer of system properties goes through `SysProps` and keeps the phone's keys refused. A new
  `VMRuntime` answer goes into `ShadowSimVMRuntime`, not into a second shadow of the class. When upstream lets a
  beamed app start the engine, take its beamed case in `scripts/jsengine-check.py` and drop the known limit.
- Depends on: `device-identity.md`, `upstream-ebc8f9ea3.md`, `upstream-9ea1631bc.md`, `upstream-fb82a13fc.md`.
