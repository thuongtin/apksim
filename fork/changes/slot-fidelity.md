# Keep time, identifier access and diagnostics consistent across launches

- PR: #131, on thuongtin/apksim
- Why: an app could measure negative elapsed time after a restart, read privileged identifiers, share an Android ID
  with an unrelated signer and observe a different UID or display density through diagnostics.
- Behavior to keep:
  - A slot checkpoint follows the app data, never a wall-clock adjustment. Do not advance instrumentation clocks.
    After a restore or any Mac reboot, Java can lead native CLOCK_MONOTONIC and CLOCK_BOOTTIME.
    Moving just the native reads would break absolute timer deadlines.
  - Only the default process publishes the install identity, checkpoints time and seeds app data. A child
    takes the ID in the same order, the saved setting first and the record second. A record with a missing
    or non-hex derived ID is logged and ignored. The boot clock is written without a sync. In beam, force the record and device folder
    even though opening their parent directory can be denied. A malformed record without saved settings
    has the same ambiguity as a lost device folder.
  - API 37 denies ordinary persistent identifier reads; a pre-Q phone-state grant gets redacted values except for primary IMEI, which still throws.
  - The target in that rule is the APK's `ApplicationInfo`, so `-Dapksim.compatTable=false` does not change it.
  - Keep installed IDs and explicit seeds. Only new, unseeded installs derive a signer-scoped ID.
  - Publish the ID and its source before app seeds and install-time. Old data lacking settings and the
    device folder uses the slot-only ID. If a new backup loses the whole device folder, it cannot be
    distinguished from that old data. If an old slot has only locks and no install or identity record,
    it cannot be distinguished from a new one. Restore both directories to retain the precise ID.
  - Read the current UID in ps and dumpsys and keep the density of an already loaded library up to date.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SlotDevice.java`, `DevicePaths.java`, `native/devicepaths.c`: boot clock and checkpoints
    - `runtime/src/main/java/dev/apksim/InstallState.java`: installation identity
    - `runtime/src/main/java/dev/apksim/PermissionGuards.java`, `ShadowSimBuild.java`, `ShadowSimTelephony.java`: identifier policy
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`, `DeviceIdentity.java`, `ElfLoader.java`, `Dumpsys.java`, `AdbShell.java`, `native/bionic_common.c`: display properties and UID
    - `scripts/phone-identity-check.py`, `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/PhoneIdentityTest.kt`, `testapks/composeapp/device-probe-known.tsv`: profile and ordinary caller checks
    - `docs/internals/host.md`, `storage-and-device.md`, `app-processes.md`, `mac-window.md`, `phone-identity.md`, `native.md`, `device-profiles.md`, `adb.md`, `scripts-docs-ci.md`, `test-app.md`: internals
    - `docs/phone-identity.md`, `docs/conformance.md`, `website/docs/devices-and-launch-options.md`, `fork/changes/simulated-phone-identity.md`: public contract and previous record
  - New files of the fork:
    - `scripts/slot-fidelity-check.py`, `testapks/slot-probe/build.sh`, `Probe.java`, `density.c`
- Proof: on a Mac with the Android SDK and NDK, after building the native runtime, Java runtime and both Compose APKs:

  ```bash
  mkdir -p work/slot-probe
  testapks/slot-probe/build.sh work/slot-probe
  python3 scripts/slot-fidelity-check.py work/slot-probe
  python3 scripts/phone-identity-parity-check.py
  python3 scripts/phone-identity-check.py
  ```
- On upstream sync: keep the startup clock under the slot lock, before app code, and the ID after settings restore.
  Recheck the platform's actual identifier methods on an SDK upgrade, especially both MEID overloads. The property
  read callback and a cached handle must see display changes as well as a fresh native property lookup.
- Depends on: `simulated-phone-identity.md`, `device-identity.md`, `installed-package-signers.md`.
