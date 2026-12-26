# Runtime permissions stay with the data slot across launches

- PR: #117, on thuongtin/apksim
- Why: a permission granted by the dialog, `permission grant` or `pm grant` was lost when the instance quit, so an app
  asked again at every start, unlike on a phone.
- Behavior to keep:
  - Allow, `permission grant` and `pm grant` are kept per data slot and package, and granted before Application.onCreate
  - "Don't allow" once is asked again with a rationale; twice is answered denied with no dialog; revoke, `permission
    reset`, `--fresh`, erasing or deleting the data and Maestro's `pm clear` forget
  - what `--permissions grant|deny`, `apksim.maestroPermissions` or `adb install -g` gives is not kept, and they still win
  - the rationale of a permission the app has is false, whatever gave it; the kept denial stays
  - permissions the manifest no longer asks for are dropped; a damaged file grants nothing and does not stop the launch
  - a test run reads and writes nothing
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Permissions.java`: constructor, `request`, `answer`, `run`
    - `runtime/src/main/java/dev/apksim/InstallState.java`: `grantInstallPermissions`, `runtimeRequested`, `rationale`
    - `runtime/src/main/java/dev/apksim/AdbShell.java`: `grantRuntime` passes `--session`
    - `runtime/src/main/java/dev/apksim/ShadowSimUiAutomation.java`, `runtime/src/main/java/dev/apksim/health/Health.java`: grant and revoke are remembered
    - `scripts/crawl.py`: the permission file is not compared by itself
    - `scripts/maestro.py`: `clear` removes it
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/PermissionStore.java`, `runtime/src/main/java/dev/apksim/HealthPermissions.java`
    - `scripts/permission-persist-check.py`
- Proof: `python3 scripts/permission-persist-check.py STATE_DIR testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk`
- On upstream sync: keep the fork's store unless upstream keeps grants across launches itself and the check passes
