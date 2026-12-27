# macOS shows a running APK under its own name and icon

- PR: #136, on thuongtin/apksim
- Why: the Dock, the menu bar and Cmd+Tab showed every instance as "java" with the JDK's icon.
- Behavior to keep:
  - a launch that may open a window has the APK's label (and an instance's name) and icon in macOS;
  - PID, stdio, environment, signals and exit status are those of a plain java launch; Linux is unchanged, and macOS registers no
    headless process (a warm headless launch runs from a standby's shell);
  - the Dock's label is the APK's: it comes from the shell's folder name (`shells/N/NAME.app`), not `CFBundleName`;
  - an app cannot write anything under `shells` but a lock's data (naming is done outside the sandbox), and
    `--no-network` keeps loopback from a shell;
  - two APKs with one label get bundles of their own; with no shell to be had the app still starts, with one line;
  - a release signs `apksim-app` with java's entitlements.
- Touches:
  - Upstream files changed:
    - `apksim`: the final exec, `APKSIM_SHELLS`, the sandbox profile (shell rules, `--no-network`'s `process-path-regex`), the warm allow list (`apksim.instanceId`)
    - `native/apksim-client.c` (`shell`, `namer`, the hand-off's `N`), `native/standby.c` (`nativeSendName`), `native/simwindow.m` (identity, icon, the app menu's name)
    - `runtime/src/main/java/dev/apksim/`: `Main`, `Host`, `SimWindow`, `Standby` (restart), `Arsc` (strings),
      `DeviceControls` (`launcherIcon`), `SlotDevice` (a language change drops the cached name)
    - `scripts/instance.py` (ID, delete), `scripts/instance-check.py`, `scripts/check-no-network.sh`, `build-native.sh`, `package-release.sh`, `sign-macos.py`
    - `docs/instances.md`, `docs/internals/mac-window.md`, `releases-and-linux.md`, `scripts-docs-ci.md`
  - New files of the fork:
    - `native/apksim-app.c`
    - `runtime/src/main/java/dev/apksim/MacIdentity.java`
    - `scripts/mac-identity-check.py`
- Proof: `python3 scripts/mac-identity-check.py` (a Mac with the Android SDK; it fails on a build without the change)
- On upstream sync: keep the shell swap as the launcher's last step before java; drop only if upstream names the process
  after the APK under the default sandbox.
