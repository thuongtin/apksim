# A turn of the main loop does not leave a frame's doFrame behind and draw without it

- PR: #65, on thuongtin/apksim
- Why: once a turn has run messages for its time it leaves the rest (#56), and the frame could be among them. `Host` takes
  a vsync the clock has passed for one that ran, so it drew before that frame's `doFrame`: the view changes of an
  overloaded main thread's coroutine were drawn outside a frame, or showed a turn late.
- Behavior to keep:
  - No message is left while the main Choreographer's frame is in the queue: every turn that passes a vsync runs its `doFrame`.
- Touches:
  - Upstream files changed:
    - `docs/internals/host.md`, `mac-window.md`, `scripts-docs-ci.md`
  - New files of the fork:
    - `runtime/src/main/java/org/robolectric/shadows/ApksimLooper.java`: `frameWaits`
    - `scripts/self-post-check.sh`: the case "with work"
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/SelfPostActivity.kt`: `?work=MS`
- Proof: with the test app running headless at PORT:

  ```bash
  scripts/self-post-check.sh PORT
  ```
- On upstream sync: `frameWaits` reads the framework's private `Choreographer.mDisplayEventReceiver.mHavePendingVsync` by
  name: check it at an `android-all` upgrade.
- Depends on: self-reposting-task.
