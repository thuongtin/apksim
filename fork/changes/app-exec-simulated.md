# Commands an app runs are answered by the simulated shell

- PR: #119, on thuongtin/apksim
- Why: `Runtime.exec` and `ProcessBuilder.start` in app code started programs on the Mac, which told the app the user's
  and the machine's names.
- Behavior to keep:
  - App code never starts a host process from Java. It gets the simulated shell with an app's rights: its own uid, no
    serial number, no grants or settings writes, its own files only. An unknown program is Android's IOException.
  - apksim's own code and the runtime's libraries still start real processes.
- Touches:
  - New files of the fork: `runtime/src/main/java/dev/apksim/AppExec.java`, `testapks/shell-fixture/`,
    `scripts/app-exec-check.py`
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `runsProgram`, its call site and method handles
    - `runtime/src/main/java/dev/apksim/AdbShell.java`: `forApp`, `cwd`, `cd`, `command`, the app hook in `exec`;
      `props` and `appUid` before the Application exists
    - `docs/internals/translator-and-caches.md`, `docs/internals/test-app.md`, `docs/internals/scripts-docs-ci.md`,
      `docs/internals/device-profiles.md`, `website/pages/limitations.md`
- Proof: `scripts/app-exec-check.py DIR`.
- On upstream sync: a new way of starting a process that upstream's translator passes through goes to AppExec, and a new
  AdbShell command stays refused to apps unless `AppExec.Shell` allows it on purpose: AdbShell has root-like rights.
- Depends on: none.
