# FileObserver, folder lists in native code, and apps for another ABI

- PR: #95, on thuongtin/apksim
- Why: three gaps the sample apps met, and one CI met.
  - `FileObserver` ran on the JDK's `WatchService`: `startWatching` threw for an observer of CLOSE_WRITE or of moves alone and for a
    folder not made yet, where a device throws nothing, and events came 2 s late on a Mac.
  - Native code had `readdir` alone: `scandir` failed with ENOSYS, and `readdir_r`, `readdir64` and `alphasort` were missing.
  - An app with 32-bit libraries only ended with an UnsatisfiedLinkError and a hint to try another engine, which cannot run
    it either. Nothing said that the build is the wrong one.
  - `mallinfo` gave more bytes in use than mapped on macOS 15, whose zones do not count all they mapped (`mac-native`).
- Behavior to keep:
  - `android.os.FileObserver` runs AOSP's own code on inotify: every mask, a missing folder without an exception, events
    within a moment, an exception from `onEvent` logged and the others still told, and a signal to its thread (EINTR) the
    end of nothing.
  - On a Mac, inotify tells of every file of a folder of any size: a file past the 4,096 that have a descriptor is looked at
    by its name every half a second. The watch's caller waits for the first 512 files alone.
  - `scandir`, `scandirat`, `alphasort`, `readdir_r` and the `64` names give native code Android's `struct dirent`.
    `alphasort` goes by the bytes of the names, on Linux too, where glibc's goes by the locale.
  - An app whose libraries are all for other ABIs still starts. The launch, and the exit line of a crash over one of its
    libraries, say which ABIs they are for and which runs here, and after a crash over a library no other engine is suggested. An app without libraries, or with one for
    this machine, hears nothing.
- Not done: OPEN, ACCESS and CLOSE_NOWRITE never come on a Mac (kqueue does not tell of them); a new name in a large folder
  is compared with all of its names; `mallinfo` is not confirmed on macOS 15; `StorageStatsManager`.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: two rows of `BASE_SHADOWS`
    - `runtime/src/main/java/dev/apksim/ElfLoader.java`: `noteOtherAbis`, `abis`, `loadShim`
    - `runtime/src/main/java/dev/apksim/ShadowSimPackageParser.java`, `runtime/src/main/java/dev/apksim/Splits.java`,
      `runtime/src/main/java/dev/apksim/Crashes.java`: the ABIs, from the splits to the exit line
    - `runtime/src/main/java/dev/apksim/EngineHint.java`, `runtime/src/main/java/dev/apksim/EngineHintCheck.java`: `overLibrary`
    - `native/bionic.c`: the folder functions and their rows of the table; `scripts/native-census.tsv`
    - `native/linux/bionic_linux.c`: `s_alphasort`; `native/native_census.h` is made from the census
    - `native/bionic_inotify.c`: `looks`, `look_by_name`, `by_number`, and `AT_ONCE` in `look`
    - `scripts/build-native.sh`, `docker/Dockerfile`: `fileobserver.c`
    - `native/bionic_common.c`: `s_mallinfo`'s mapped bytes
    - `scripts/check-exit-statuses.sh`, `scripts/split-fixture-check.sh`, `scripts/native-loader-check.sh`,
      `docs/stub-census.tsv`: the checks
    - `testapks/loader-fixture/libcfixture.c`, both `libloaderfixture.so`, `NativeLoaderTest.kt`: `folderLists`
    - `testapks/loader-fixture/inotifyfixture.c`, both `libinotifyfixture.so`, `InotifyFixture.kt`, `InotifyTest.kt`: `crowd`,
      and the signal of `FileObserverTest`
    - `runtime/src/main/java/dev/apksim/ShadowSimFileObserver.java`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/FileObserverTest.kt`: upstream has files of
      these names since the sync to e03403db (see "On upstream sync")
    - `docs/internals/native.md`, `docs/internals/storage-and-device.md`, `docs/internals/translator-and-caches.md`,
      `docs/internals/scripts-docs-ci.md`, `docs/exit-statuses.md`, `website/pages/limitations.md`
  - New files of the fork:
    - `native/fileobserver.c`
- Proof: after `scripts/build.sh`, `scripts/build-native.sh` and a build of the test app's two APKs:

  ```bash
  OUTS=testapks/composeapp/app/build/outputs/apk
  python3 scripts/instrument.py $OUTS/debug/app-debug.apk $OUTS/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.FileObserverTest,dev.apksim.composeapp.InotifyTest,dev.apksim.composeapp.NativeLoaderTest
  scripts/check-exit-statuses.sh
  scripts/split-fixture-check.sh
  ```
- On upstream sync: drop the part upstream passes the proof without. Upstream's own shims of the folder functions replace
  these row by row in the census.
  Upstream's own `ShadowSimFileObserver` (the sync to e03403db) keeps Robolectric's watcher and skips a folder that is not
  there; the fork's stays, as it has every mask and no delay. Of upstream's two tests, the second expected a watch of a
  file that does not exist to work on a later start, which inotify does not give a device either: it watches the folder
  itself now.
  Upstream e325e7cb refuses a library built for another CPU in `ElfLoader` and names it, on the exit line too (its 1429):
  the exit line is upstream's. `Crashes` still suggests no engine after a crash over a library of an app for other ABIs
  (`overLibrary`).
- Depends on: none.
