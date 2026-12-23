# Activities made from the component's name

- PR: #67, on thuongtin/apksim
- Why: a large social app keeps its launcher activity in a dex file it unpacks itself at the first launch. Until then its
  `AppComponentFactory` answers with a splash of another class, which calls `recreate()` when the files are there. apksim
  looked the class up before it asked the factory, so the app ended with `ClassNotFoundException` (exit 10).
- Behavior to keep:
  - The factory is asked for the component's class name, and its answer is taken whatever its class is.
  - `recreate`, a configuration change, `process-death` and `apksim replay` ask for the same name again, not for the class
    of the instance that goes.
  - The component name, ActivityInfo, title, theme and soft input mode of the activity are the component's.
  - A running activity is found by its component's name for `singleTop` and `singleTask`.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/org/robolectric/android/controller/ActivityController.java`: `launch`,
      `componentClassName`, `instantiateActivity`, `describeAsComponent`
    - `runtime/src/main/java/dev/apksim/Host.java`, `TestActivities.java`, `DeviceControls.java`, `FlightRecorder.java`,
      `Replay.java`: the callers
    - `scripts/ci-smoke.sh`: the "Stand-in" check
    - `testapks/composeapp/app/src/main/AndroidManifest.xml`,
      `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeAppComponentFactory.kt`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/StartActivityTest.kt`
    - `docs/internals/robolectric-overrides.md`
  - New files of the fork:
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/StandInActivity.kt`
- Proof:

  ```bash
  ./apksim --instrument TEST.apk -e startActivities true -e class dev.apksim.composeapp.StartActivityTest APP.apk -- --start-activities
  ```
- On upstream sync: a new `Robolectric.buildActivity(` in `runtime/src/main/java/dev/apksim` goes through
  `ActivityController.launch`. Drop this change when upstream passes the proof without it.
- Depends on: none.
