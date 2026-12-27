# The runtime's counters are numbers

- PR: #138 on thuongtin/apksim
- Why: `Debug.getRuntimeStat` answered null and `getRuntimeStats` an empty map, where a device has a number for each name. A
  large app's memory monitor failed on the null every few seconds for as long as it ran, so it never had a memory level.
- Behavior to keep:
  - Every name of `VMDebug.runtimeStatsMap` has a value from the JVM's collector and allocation counters; an unknown name is
    still null. `Debug.threadCpuTimeNanos` is the calling thread's processor time.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: one row in `BASE_SHADOWS`
    - `runtime/src/main/java/dev/apksim/ShadowSimDebug.java`: `getRuntimeStats` (upstream has the class for the native heap)
    - `docs/stub-census.tsv`: the four methods
    - `docs/internals/robolectric-overrides.md`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DeviceAbiTest.kt`
    - `testapks/composeapp/device-probe-known.tsv`: two rows gone
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/ShadowSimVMDebug.java`
- Proof: `DeviceAbiTest.theRuntimesCountersAreNumbers` and `aThreadKnowsItsProcessorTime`.
- On upstream sync: drop it when upstream answers these itself and the tests pass without this change's code.
- Depends on: none.
