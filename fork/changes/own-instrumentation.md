# The main loop runs with an app's own Instrumentation

- PR: #34, on thuongtin/apksim
- Why: an app may put an Instrumentation of its own into ActivityThread, as plugin frameworks and start-up monitors do.
  Robolectric's looper runs on MessageQueue's test methods, which the framework refuses when that Instrumentation is not
  instrumenting: the main loop ended with an IllegalStateException and a large app stopped at its start. It also keeps the
  process's receivers and permissions in that Instrumentation's shadow, and a new one had none.
- Behavior to keep:
  - After an app replaces ActivityThread's `mInstrumentation` with a plain `Instrumentation`, posted and delayed messages
    of the main thread go on running.
  - The app keeps its permissions, its registered receivers and sticky broadcasts then, and the activities it starts open.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/TestActivities.java`: `ShadowSimInstrumentation.isInstrumenting` and `__constructor__`
    - `docs/internals/robolectric-overrides.md`: the entry about it
  - New files of the fork:
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/OwnInstrumentationTest.kt`
- Proof: after `scripts/build.sh`, with the test app built:

  ```bash
  python3 scripts/instrument.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk -e class dev.apksim.composeapp.OwnInstrumentationTest
  ```
- On upstream sync: drop this change when upstream's runtime passes the test without it (the test stays).
- Depends on: none.
