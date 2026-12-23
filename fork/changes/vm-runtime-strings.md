# VMRuntime names the runtime it is

- PR: #61, on thuongtin/apksim
- Why: `VMRuntime.vmInstructionSet()`, `vmVersion()`, `vmLibrary()` and `classPath()` had no shadow and answered null. A
  native library loader that several large apps share puts the instruction set into a path, and the app ended in a
  NullPointerException as it started.
- Behavior to keep:
  - `vmInstructionSet` is what `getCurrentInstructionSet` says, `vmVersion` "2.1.0" as `java.vm.version`, `vmLibrary`
    "libart.so" and `classPath` ".", in a running instance and in a test run, with native allocation counting or without.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: the row in `BASE_SHADOWS`
    - `runtime/src/main/java/dev/apksim/NativeMemory.java`: its shadow of the same class extends the new one
    - `docs/stub-census.tsv`: the four methods, and who shadows the others
    - `docs/internals/robolectric-overrides.md`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/InstallStateActivity.kt`, `scripts/ci-smoke.sh`:
      the "runtime" line of `apksim://install`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/ShadowSimVMRuntime.java`
- Proof: `DeviceAbiTest.theRuntimeNamesItself` for a test run. A running instance has another shadow of the class
  (`NativeMemory.ShadowNativeCountingVMRuntime`, which must keep `extends ShadowSimVMRuntime`): `scripts/ci-smoke.sh`'s "Install
  state" step has that one.
- On upstream sync: drop it when upstream answers these itself and the test passes without this change's code.
- Depends on: none.
