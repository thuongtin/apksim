# A task that posts itself again until some time has passed ends

- PR: #56, on thuongtin/apksim
- Why: a turn of the main loop ran the queue until nothing was due, with the clock standing still. A task that posts
  itself again with no delay until its Scroller has ended (a wheel picker) was always due, so the turn never ended: a
  large messaging app hung at its first screen and the watchdog ended it (exit 11).
- Behavior to keep:
  - In a running instance a turn leaves a message once it has run them for 16 ms (100 ms while an activity starts and
    until the first frame), but only one posted at the time the clock still shows; order is the queue's.
    It leaves none while the Choreographer's frame is still in the queue (`frame-left-behind.md`).
  - Each such turn still runs the vsync that came due, so frames and taps go on under the task.
  - The clock moves by the whole step whether or not a message is left. Test runs keep Robolectric's `idle`.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Host.java`: every `looper.idle()` and `idleFor` of the loop and of `fastDrag`
    - `runtime/src/main/java/org/robolectric/android/controller/ActivityController.java`: four `idle` calls
    - `runtime/src/main/java/dev/apksim/ClassCacheKeyCheck.java`: `ApksimLooper` in `OWN`
    - `scripts/ci-smoke.sh`, `testapks/composeapp/app/src/main/AndroidManifest.xml`
    - `docs/internals/host.md`, `robolectric-overrides.md`, `mac-window.md`, `scripts-docs-ci.md`
  - New files of the fork:
    - `runtime/src/main/java/org/robolectric/shadows/ApksimLooper.java`
    - `scripts/self-post-check.sh`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/SelfPostActivity.kt`
- Proof: with the test app running headless at PORT:

  ```bash
  scripts/self-post-check.sh PORT
  ```
- On upstream sync: a new `looper.idle()` or `idleFor` in `Host`'s loop goes through `ApksimLooper`. At a Robolectric
  upgrade compare it with `ShadowPausedLooper.IdlingRunnable`. Drop this change when upstream's loop passes the proof.
- Depends on: none.
