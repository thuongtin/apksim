# An idle handler that throws is logged and dropped

- PR: #80, on thuongtin/apksim
- Why: `MessageQueue.next` calls each idle handler inside a `try` that logs "IdleHandler threw exception" and removes that
  handler. apksim's loop and Robolectric's called them bare on the main looper, so an app whose handler throws ended.
  Found by reading the code beside `surface-callback-exception.md`; no app is known to need it.
- Behavior to keep:
  - Whatever an idle handler throws, an `Error` too, is logged with `Log.wtf` and does not reach the caller.
  - That handler is not called again. The ones after it are called in the same round.
  - The same in a running instance and in a test run.
- Not done: the log's tag is "MessageQueue"; Android 17's is "DeliQueue" or "LegacyMessageQueue". Not compared with a device.
- Touches:
  - Upstream files changed:
    - `scripts/relocate-libs.java`: `patchShadowPausedLooper`
    - `scripts/replaced-class-check.sh`, `testapks/replaced-class-fixture/` (manifest, `SurfaceActivity`, both APKs)
    - `docs/internals/robolectric-overrides.md`, `media.md`, `test-app.md`, `scripts-docs-ci.md`
  - New files of the fork:
    - `runtime/src/main/java/org/robolectric/shadows/ApksimLooper.java` (from #56): `queueIdle`
    - `testapks/replaced-class-fixture/src/dev/apksim/replacedfixture/IdleActivity.java`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/IdleHandlerTest.kt`
- Proof: `scripts/replaced-class-check.sh`, the line "IdleHandler", and in a test run:

  ```bash
  ./apksim --instrument testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.IdleHandlerTest testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: drop the `relocate-libs.java` part when Robolectric's `ShadowPausedLooper` catches these itself (the
  build fails when it no longer calls `queueIdle`).
- Depends on: #56 (`self-reposting-task.md`), which has `ApksimLooper`; #73 (`surface-callback-exception.md`) for the
  SurfaceView lines of the check.
