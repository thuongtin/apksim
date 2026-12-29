# /proc/self/smaps has one entry on a Mac

- PR: #64, on thuongtin/apksim
- Why: a large photo app takes the page size from the first `KernelPageSize` line of `/proc/self/smaps`. A Mac has no such file and
  apksim served none, so the app ended before its first screen (`IllegalStateException: Could not get page size`).
- Behavior to keep:
  - One entry for the whole process, named `[rollup]`: the page size `Os.sysconf` says, and the memory as macOS counts it, with no
    swap, as `status` and `meminfo` say.
  - It names no library and no library's address. `/proc/self/maps` is still not there.
  - With `--proc-maps` the file is upstream's full `smaps` instead (`proc-self-maps.md`), every way of opening it (`freopen`
    included).
  - Nothing changes on Linux, where the kernel's file is read.
- Touches:
  - Upstream files changed:
    - `native/devicepaths.c`: `P_SMAPS`, `smaps_text`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/ProcFilesTest.kt`: the new test, and
      `thereAreNoMadeUpMaps` asks for `maps` only
    - `docs/internals/storage-and-device.md`
- Proof: `ProcFilesTest.smapsTellsThePageSizeAndTheMemory`
- On upstream sync: drop it when upstream serves the file and the test passes without this change's code.
- Depends on: none.
