# Bring in upstream through ebc8f9ea3 without losing the device identity or the fork's enqueued job work

- PR: #157 on thuongtin/apksim
- Why: upstream's 11 commits let `setprop` write Java's `SystemProperties`, route jobs to the process their service
  declares, and give Linux's main thread the process's id, where the fork had changed the same code.
- Behavior to keep:
  - `setprop` cannot change the device's identity: Java, native code and `/proc` go on saying the same device. Since the
    sync to 1aeb571f4 a `ro.*` property is write-once (upstream's rule, which also reaches native code), so only one
    with no value can be set; `gsm.*` and `persist.radio.*` are still refused (`upstream-1aeb571f4.md`).
  - A job with enqueued work runs in the process that enqueued it, which holds the work. Any other job runs in the process its
    service declares, a `JobServiceEngine` service too.
  - A run handed to another process has a number no other process gives (its pid is in it): two processes' first jobs
    in one service process are two runs, each ending and stopping on its own.
  - The Mac's thread ids, `/proc/self/maps`, `smaps` and `task` are as before: upstream's TID swap is Linux's only.
  - The fork's `mkfifoat` follows the same device paths as upstream's `mkdirat` (`map_at` in `devicepaths.c`).
  - `__loader_dladdr` and `__loader_dl_iterate_phdr` stay in the Linux table beside upstream's scheduling calls.
  - Hiding the app for the lock screen does not trim its memory, and drops upstream's picture-in-picture request.
  - App code reads ART's `os.arch` (`x86_64`, `AppProperties`), so upstream's `rawCallsAnswerAsTheKernelNotTheCLibrary`
    also accepts it where it asks for HotSpot's `amd64`.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/AdbShell.java`: `phoneProperty` (was `identityProperty`)
    - `runtime/src/main/java/dev/apksim/BackgroundWork.java`, `AppProcesses.java`, `ShadowSimJobScheduler.java`: the
      two sides' job runs
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: `hide`
    - `native/devicepaths.c`, `native/elfloader.h`, `native/linux/bionic_linux.c`, `native/native_census.h`
    - `scripts/ci-changes.sh`, `scripts/native-loader-check.sh`: both sides' fixtures
    - `scripts/adb-check.py`: the refused keys
    - `testapks/loader-fixture/build.sh`, `rawfixture.c`, and the libraries built from them
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`
    - `testapks/process-fixture/src/dev/apksim/processes/MainActivity.java`, and `testapks/process-fixture/process-fixture.apk` built from it
    - `docs/internals/adb.md`, `app-processes.md`, `native.md`, `scripts-docs-ci.md`, `translator-and-caches.md`,
      `website/docs/adb-device.md`, `website/pages/limitations.md`
  - New files of the fork: none
- Proof:
  `python3 scripts/run-quick-checks.py -j 4`, `scripts/adb-check.py`, `scripts/job-check.sh`,
  `scripts/app-processes-check.sh`, `scripts/native-loader-check.sh`, `scripts/check-translator.sh`.
- On upstream sync: a new writer of system properties goes through `SysProps`, which the native properties read
  too, and keeps the simulated phone's keys refused (`PropSpec.parse`, `AdbShell.phoneProperty`). `native_census.h` is generated (`scripts/native-census.py --update`), never merged by hand.
- Depends on: job-service-engine, declared-process-slot, device-identity.
