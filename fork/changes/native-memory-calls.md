# Native code reads the device's memory and the heap's figures

- PR: #86, on thuongtin/apksim
- Why: `sysinfo`, `mallinfo` and `__cfi_slowpath` had no implementation. Libraries of several large social apps call them, and the
  stub's answer tells of a device without memory. `sysconf` told of the Mac's memory where `/proc/meminfo` told of the device's.
- Behavior to keep:
  - On a Mac `sysinfo` (also as a system call), `sysconf`'s memory pages, `get_phys_pages` and `/proc/meminfo` tell of the
    same memory, with a named device and without. The calls open no file, take no lock and leave `errno` alone. `get_nprocs` and `get_nprocs_conf` agree with `sysconf`.
  - `mallinfo` has bionic's 64-bit fields, on the Mac and on Linux, and counts what is allocated.
  - `__cfi_slowpath` and `__cfi_slowpath_diag` return: no call is refused.
- Touches:
  - Upstream files changed:
    - `native/devicepaths.c`: `apksim_memory`, and `mem_total_kb` and `mem_free_kb` as atomics
    - `native/bionic_sys.c`: `bionic_memory`, `s_sysinfo`; its declaration in `native/elfloader.h`
    - `native/bionic.c`: `s_sysconf`, `s_get_nprocs`, `s_get_nprocs_conf`, `s_get_phys_pages`, `s_get_avphys_pages`
    - `native/bionic_common.c`: `s_cfi_slowpath`, `s_cfi_slowpath_diag`, `s_mallinfo`
    - `native/rawsyscalls.c`: call 179
    - `scripts/native-census.tsv`: the rows of these names
    - `testapks/loader-fixture/libcfixture.c`: `check_memory_calls`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: `nativeCodeReadsTheDevicesMemoryAndTheHeaps`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/libloaderfixture.so`:
      the fixture, built again
    - `docs/internals/native.md`: the bullets before `sysconf`'s; `docs/internals/storage-and-device.md`: `Os.sysconf`
- Proof: `scripts/native-loader-check.sh`, whose `NativeLoaderTest.nativeCodeReadsTheDevicesMemoryAndTheHeaps` runs the case
- Not done: on Linux `sysinfo` tells of the host on a named device too. A bad call into a library built with CFI is not caught.
  `mallinfo` on a Mac walks the heap (over 1 ms with a million blocks).
- On upstream sync: when upstream has one of these names, take its version if the case still passes. Build the fixture from the merged
  source again rather than choosing one side's `.so`.
- Depends on: none.
