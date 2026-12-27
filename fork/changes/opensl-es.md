# OpenSL ES: native players and recorders have sound

- PR: #145 on thuongtin/apksim
- Why: `slCreateEngine` was a stub that failed and `dlopen("libOpenSLES.so")` was NULL, so native code that plays or records through it was
  silent. In a large video app that is the editor's preview, one of its players, its audio effects, its mini games and live calls.
- Behavior to keep:
  - PCM buffer queues play and record at the pace of a device, through the same mute, taps, `--mic` and permission as Java's audio.
  - Callbacks run with no lock held and may call any function of the object; `Destroy` waits for a running one.
  - A thread that ends leaves no Java thread, and the caller's pending exception stays pending.
  - An output mix in use by a player is not destroyed.
  - What is not implemented is refused with OpenSL ES's result for it, not accepted silently.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`, `native/linux/bionic_linux.c`: `bionic_lookup`; `native/jnigraphics.c`: the call of `opensles_init`
    - `native/elfloader.c`: `elf_system_lib` without `libOpenSLES.so`; `native/elfloader.h`, `native/bionic_common.c` (a
      comment)
    - `scripts/build-native.sh`, `docker/Dockerfile`: the new source file
    - `scripts/ci-changes.sh`, `native-census.py`, `native-census.tsv`, `native-stubs-check.py`,
      `native-loader-check.sh`, `subsystem-audit.py`, `ci-tests.sh`
    - `docs/internals/native.md`, `media.md`, `open-work.md`; `docs/corpus.md`, `plan.md`, `ios-simulator-parity.md`;
      three `website/` pages
    - `testapks/loader-fixture/build.sh`, `libcfixture.c`;
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt` (a comment),
      `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so`
  - New files of the fork:
    - `native/opensles.c`, `native/javathread.h`, `runtime/src/main/java/dev/apksim/video/OpenSles.java`
    - `testapks/loader-fixture/slesfixture.c`,
      `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/SlesFixture.kt`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/OpenSlesTest.kt`,
      `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libslesfixture.so`
- Proof: `OpenSlesTest`; its recorder with `--mic synthetic`.
- On upstream sync: if upstream gets an OpenSL ES of its own, take it when `OpenSlesTest` passes with it.
- Depends on: nothing.
