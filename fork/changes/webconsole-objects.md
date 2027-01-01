# `webconsole` writes what an object a page's console took held

- PR: #181, on thuongtin/apksim
- Why: A page of a large app reported a failure as `console.error(object)`. The log had "Object" and nothing of the
  server's error code in it, as a device's has; a device is read with a remote inspector, which a page here has not.
- Behavior to keep:
  - `webconsole errors|all` adds a line `I/apksim: console(LINE) argument N: JSON` (8192 characters at most) for each
    object a console line took, for error, warning and assert or for every level, and for an object that was thrown.
    The console line and the app's `onConsoleMessage` are unchanged.
  - Off at every start: a new process, and `restart`. Nothing but the control command turns it on.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Host.java`: `webconsole` in the commands, `restart`
    - `runtime/src/main/java/dev/apksim/WebViews.java`: `consoleObjects`
    - `runtime/src/main/java/dev/apksim/web/WebPage.java`: `console`, `contents`
    - `scripts/webview-engine-check.py`: `console_objects`; `scripts/webview-engine-check.sh`: `state12`
    - `docs/internals/control-commands.md`, `website/docs/debugging.md`
  - New files of the fork: none
- Proof: `scripts/webview-engine-check.sh`.
- On upstream sync: if upstream gives a page an inspector, or writes console objects out itself, drop this for theirs.
- Depends on: `webview-engine.md`.
