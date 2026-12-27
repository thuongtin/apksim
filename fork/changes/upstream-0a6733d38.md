# Bring in upstream through 0a6733d38 without losing the fork's device behavior

- PR: #147 on thuongtin/apksim
- Why: upstream's 41 commits meet the fork in runtime permissions, native system properties, the start of an activity,
  the launcher's JVM flags, the MCP check and the checks' temporary folders, and add a permission dialog on screen,
  special-access Settings pages and a Linux VPN that did not know the fork's rules.
- Behavior to keep:
  - What a person answers on the `--permissions screen` dialog is remembered (runtime-permissions-kept). Dismissing it
    (Back, a tap outside) is denied for now and not remembered, as on a device: upstream has nothing to remember.
  - An answer by `permission allow|deny` is remembered and returns the store's own reply.
  - The special-access pages start through `AppTasks.start`, as every activity of the app does.
  - System properties are the fork's (`Build`'s values, native-sdk-property). Upstream's two-property table (59c4774a7)
    is not kept: the fork's answers both of its names and more. Upstream's cases for an absent property, the codename
    and `__system_property_read` are in the loader fixture.
  - `mcp-check.py` takes `--keep` or `--bench`, and keeps its folder through `check-temp-files.py`'s rules.
  - The checks that take upstream's safe `mktemp` form still remove their folder as before.
- Touches:
  - Upstream files changed:
    - `apksim`: upstream's VPN `--add-opens` on Linux before the fork's `exec`
    - `runtime/src/main/java/dev/apksim/Host.java`, `ControlCheck.java`, `Standby.java`, `InstallState.java`,
      `SpecialAccess.java`: the merge of both sides
    - `runtime/src/main/java/dev/apksim/Permissions.java`: the dialog's answers
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: the activity of the controller given to `replaced`
    - `native/bionic.c`, `bionic_common.c`, `native/linux/bionic_linux.c`: the fork's properties
    - `testapks/loader-fixture/loaderfixture.c` and both `libloaderfixture.so`: both sides' cases, rebuilt
    - `scripts/aaudio-launch-check.sh`, `check-migrate-state.sh`, `check-sandbox-writes.sh`, `check-state-folders.sh`,
      `check-train-status.sh`, `ci-changes.sh`, `mcp-check.py`: both sides' rules
    - `scripts/ci-smoke.sh`, `ci-tests.sh`, `bisect-rec-check.py`, `pr-evidence-two-apks-check.py`: `# temp:` notes
    - `docs/internals/control-commands.md`, `native.md`, `rendering.md`, `scripts-docs-ci.md`,
      `storage-and-device.md`, `test-app.md`, `website/docs/configuration-reference.md`,
      `website/pages/automation.md`, `limitations.md`
  - New files of the fork: none
- Proof:
  `python3 scripts/run-quick-checks.py -j 4`, `python3 scripts/permission-persist-check.py STATE_DIR APP.apk`,
  `scripts/native-loader-check.sh`, `python3 scripts/special-access-check.py PORT` (access-fixture with
  `--permissions screen`), `python3 scripts/check-temp-files.py`, `scripts/check-sandbox-writes.sh`.
- On upstream sync: take upstream's permission dialog changes, but keep the two kinds of answer apart. Drop the
  difference in system properties from this list once upstream's table answers what `NativeLoaderTest` asks.
- Depends on: runtime-permissions-kept, native-sdk-property, checks-temp-files.
