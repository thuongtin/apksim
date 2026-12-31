# Commands an app runs are answered by the simulated shell

- PR: #119, on thuongtin/apksim
- Why: `Runtime.exec` and `ProcessBuilder.start` in app code started programs on the Mac, which told the app the user's
  and the machine's names.
- Behavior to keep:
  - `Runtime.exec` and `ProcessBuilder` in app code, called directly, by method reference or by `Method.invoke`, start
    no host process (not covered: `MethodHandles.Lookup`, native code, the packages `onHotSpot` exempts). It gets the simulated shell with an app's rights: its own uid, no
    serial number, no grants or settings writes, its own files only. An unknown program is Android's IOException.
  - An app's `getprop` reads a retail device's values and what its `Build` reads; adb shell's is unchanged. With no named
    device `Build.TYPE` is `user` and `Build.TAGS` `release-keys`.
  - `Build.IS_USER`, `IS_USERDEBUG` and `IS_ENG` follow the final `Build.TYPE`, `--build`'s too.
  - apksim's own code and the runtime's libraries still start real processes.
  - App code's `ProcessBuilder.environment()` holds what a program gets and nothing of the Mac's, and the program gets
    the map as the app left it (`shell-grep-and-environment-map.md`).
- Touches:
  - New files of the fork: `runtime/src/main/java/dev/apksim/AppExec.java`, `AppScript.java`,
    `LogcatOptions.java`, `testapks/shell-fixture/`, `scripts/app-exec-check.py`
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `runsProgram`, its call site and method handles
    - `runtime/src/main/java/dev/apksim/AdbShell.java`: `forApp`, `cwd`, `cd`, `command`, the app hook in `exec`;
      `props` and `appUid` before the Application exists; `logcat` reads its words through `LogcatOptions`
    - `runtime/src/main/java/dev/apksim/JniNames.java`: `method` and `arguments` send a reflected start to AppExec
    - `runtime/src/main/java/dev/apksim/dex/ArtAccess.java`: `onHotSpot`
    - `runtime/src/main/java/dev/apksim/DeviceIdentity.java`: `retailBuild`, `asBuild`, `typeFlags`
    - `testapks/composeapp/device-probe-known.tsv`: no `build.TAGS` and `build.TYPE` lines
    - `docs/internals/translator-and-caches.md`, `docs/internals/test-app.md`, `docs/internals/scripts-docs-ci.md`,
      `docs/internals/device-profiles.md`, `website/pages/limitations.md`
- Proof: `scripts/app-exec-check.py DIR`.
- On upstream sync: a new way of starting a process that upstream's translator passes through goes to AppExec, and a new
  AdbShell command stays refused to apps unless `AppExec.Shell` allows it on purpose: AdbShell has root-like rights.
- Depends on: none.
