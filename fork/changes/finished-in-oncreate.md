# An activity that finished in onCreate is not started

- PR: #41, on thuongtin/apksim
- Why: a splash or sign-in screen that starts the next one and calls finish() in onCreate goes straight to onDestroy on a
  device. Here it went on through onStart, onResume and onStop, and a large messaging app crashed in an onResume that reads
  what its onCreate had not set.
- Behavior to keep:
  - finish() in onCreate: onCreate, onDestroy. finish() in onStart: onCreate, onStart, onStop, onDestroy.
  - The same for an instance made by `recreate()` or by a configuration change.
  - Such an activity's window is never shown, a test that launches one gets it destroyed (not a NullPointerException in
    `windowFocusChanged`), and pausing the one on top does not give it an onPause.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/org/robolectric/android/controller/ActivityController.java`: `finishedBeforeStart` and the
      returns in `start`, `restoreInstanceState`, `postCreate`, `resume`, `topActivityResumed`, `visible`,
      `windowFocusChanged`, `pause`, `stop`,
      `configurationChange` and `recreate`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/SignInActivity.kt`: `SignInRedirectActivity` throws once
      started, resumed or stopped
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/StartActivityTest.kt`: seven tests
    - `docs/internals/robolectric-overrides.md`, `docs/internals/host.md`
- Proof:
  ```bash
  python3 scripts/instrument.py APP.apk TEST.apk -e startActivities true -e class dev.apksim.composeapp.StartActivityTest -- --start-activities
  ```
  and the sign-in steps of `scripts/ci-smoke.sh`
- On upstream sync: when upstream's `ActivityController` looks at `isFinishing()` itself, take its version and keep the tests.
- Depends on: none.
