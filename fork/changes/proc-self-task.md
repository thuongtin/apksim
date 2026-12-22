# /proc/self/task lists the main thread

- PR: #35, on thuongtin/apksim
- Why: on a Mac `/proc/self/task` was not found. A monitoring library of a large app opens the folder and does not check
  that it could, so `readdir` of a null pointer ended the process. A device lets every app read it.
- Behavior to keep:
  - On a Mac `/proc/self/task` and `/proc/PID/task` list a folder with the process's id, and its `stat`, `status`, `comm`,
    `statm` and `cmdline` say what the process's own do.
  - Nothing there can be made, and a folder of a thread that is not listed is not found.
- Touches:
  - Upstream files changed:
    - `native/devicepaths.c`: `proc_file`, `proc_folder`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/ProcFilesTest.kt`: `theMainThreadHasItsFolder`
    - `testapks/loader-fixture/processorfixture.c`: `check_kernel_files`, and `libloaderfixture.so` built from it
    - `docs/internals/storage-and-device.md`: the entry about /proc
- Proof: `scripts/native-loader-check.sh`, which runs `ProcFilesTest`
- On upstream sync: drop this change when upstream lists the threads itself and the test passes (the test stays).
- Depends on: none.
