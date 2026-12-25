# A tapped notification's intent arrives before anything resumes

- PR: #111, on thuongtin/apksim
- Why: upstream brings a hidden app back before it sends the tap's intent, so a running `singleTask` activity resumes on
  its old intent and only then gets `onNewIntent`, and an activity below a newly opened one resumes. A sign-in that waits
  in that activity, or behind a page in the instance's browser, takes this for a cancel.
- Behavior to keep:
  - A tap on a hidden app (home, lock, a page in the browser) delivers `onNewIntent` before `onResume`.
  - A tap that opens a new activity does not resume the one below first.
  - A tap on a cancelled intent does not leave the app to be brought back by its next start of its own.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: `tapped`, `leaveWearHome`, `taskToFront`, `notifications`
    - `runtime/src/main/java/dev/apksim/Notifications.java`: no `toFront` for a cancelled intent
    - `scripts/push-check.py`, `testapks/push-fixture` (`MainActivity.onResume` logs), `docs/internals/control-commands.md`
- Proof:
  ```bash
  python3 scripts/push-check.py
  ```
- On upstream sync: when upstream delivers the intent before it brings the app back, take its version and keep the check.
- Depends on: none.
