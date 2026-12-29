# /proc/self/maps on a Mac, when a launch asks for it

- PR: #149, on thuongtin/apksim
- Why: a security library in a large video app opens `/proc/self/maps` with its own system calls and reads through the FILE without
  checking it. A Mac has no such file, so the app ended about 10 seconds after a launch with the network on.
- Behavior to keep:
  - Off by default: without `--proc-maps` the file is not there, as before, and `smaps` is the one entry of
    `proc-self-smaps.md`. Upstream's `maps` and full `smaps` (its #1095) are served only with the option: one mechanism, never two.
  - The listing is true: every region macOS lists, with its protection at the open. Nothing is hidden, and nothing gets a name of
    Android's. A host file outside the app's folders is named by its last part only (those under `/System`, `/usr` and `/dev`
    keep their paths, which name nobody).
  - A file in apksim's own folders is named by its path on the Mac, as `getFilesDir` and `sourceDir` answer it. Changing one means
    changing both at the same time, or the two sources disagree.
  - An app's library is listed by its full path, at its real addresses, also where the loader copied it into anonymous
    memory.
  - The sums of `smaps` are the resident memory of `status` and `statm`, and a page other processes share through the dyld
    shared cache is not counted as private. Upstream's counts came from the files' pages in the Mac's memory and summed to
    several times `VmRSS`, so an app that meters itself by them thought it was out of memory.
  - Nothing changes on Linux, where the kernel's file is read.
- Touches:
  - Upstream files changed:
    - `native/devicepaths.c`: `maps_on`, `maps_asked`, the `maps_on` checks in upstream's open paths and listing, `maps_path`,
      `maps_footprint`, the shared cache's submap and the split into shared and private in `maps_count`
    - `scripts/native-maps-check.c`: sets `maps_asked`, as a launch with the option
    - `apksim`, `scripts/launch-options.tsv`, `runtime/src/main/java/dev/apksim/DevicePaths.java`, `runtime/src/main/java/dev/apksim/AppProcesses.java`: the option
    - `testapks/loader-fixture/build.sh`, `scripts/native-loader-check.sh`: the fixture and its run
    - `scripts/ci-changes.sh`: the fixture and its test make the loader leg run
    - `docs/internals/storage-and-device.md`
  - New files of the fork:
    - `testapks/loader-fixture/mapsfixture.c`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/MapsFixture.kt`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/ProcMapsTest.kt`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libmapsfixture.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/libmapsfixture.so`
- Proof: `ProcMapsTest` with `--proc-maps` (skipped on a Linux host, whose own file it is); `ProcFilesTest.thereAreNoMadeUpMaps` without it;
  `ProcFilesTest.smapsSumsAreTheResidentMemory` with it
- On upstream sync: drop it when upstream serves a true listing and `ProcMapsTest` passes without this change's code.
- Depends on: `proc-self-smaps.md` (the same table of files).
