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
  - A running activity is found by its component's name for `singleTop` and `singleTask`, and by `am start`, which brings it
    to the front. `activity`, `stack`, `windows`, `ui`, `ui-tree`, the agent events and `dumpsys` name the component.
  - When neither the factory nor the no-arg constructor makes the activity, the factory's exception ends the start: it names
    the class that is really missing. The second failure is suppressed in it.
- Not done:
  - `ActivityScenario.launch` (and Robolectric's own `buildActivity(Class)`) for a component without a class in the APK: it
    looks the class up before it asks the factory.
  - The exit line's "the last activity, X, finished", the failure bundles and the time-out diagnostics name the instance's
    own class, which is the one to look for in the code.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/org/robolectric/android/controller/ActivityController.java`: `launch`,
      `componentClassName`, `instantiateActivity`, `describeAsComponent`
    - `runtime/src/main/java/dev/apksim/Host.java`, `TestActivities.java`, `DeviceControls.java`, `FlightRecorder.java`,
      `Replay.java`: the callers
    - `runtime/src/main/java/dev/apksim/Dumpsys.java`, `ViewTree.java`, `AgentEvents.java`: the name they print
    - `scripts/ci-smoke.sh`: the "Stand-in" check
    - `testapks/composeapp/app/src/main/AndroidManifest.xml`,
      `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeAppComponentFactory.kt`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/StartActivityTest.kt`
    - `docs/internals/robolectric-overrides.md`, `docs/ui-inspection.md`
  - New files of the fork:
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/StandInActivity.kt`
- Proof:

  ```bash
  python3 scripts/instrument.py APP.apk TEST.apk -e startActivities true -e class dev.apksim.composeapp.StartActivityTest -- --start-activities
  ```
- On upstream sync: a new `Robolectric.buildActivity(` in `runtime/src/main/java/dev/apksim` goes through
  `ActivityController.launch`. Drop this change when upstream passes the proof without it.
- Depends on: none.
