# A native library can name its memory

- PR: #NN, on thuongtin/apksim
- Why: `prctl(PR_SET_VMA, PR_SET_VMA_ANON_NAME, ...)` was EINVAL. A large app's launcher library names the page it keeps its
  crash notes in, gave the page up when it could not, and the app ended at its start with an OutOfMemoryError.
- Behavior to keep:
  - On a Mac that request answers 0 for what Linux takes, imported or as a raw system call, and the memory stays as it was.
  - It is EINVAL for a name of 80 characters or more, a character Linux refuses in one, an address inside a page and a
    length past the end of memory.
  - A refused `prctl` also sets the errno that code compiled for Android reads.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `name_memory`, `s_prctl`
    - `testapks/loader-fixture/rawfixture.c`: the `memoryNames` check
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/librawfixture.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/librawfixture.so`:
      the fixture, built again
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: `prctlNamesMemory`
    - `docs/internals/native.md`: "Libraries that make their own system calls"
- Proof: `scripts/native-loader-check.sh`, which runs `NativeLoaderTest`
- On upstream sync: when upstream answers PR_SET_VMA, take its `s_prctl` if `prctlNamesMemory` passes with it. Build the fixture
  from the merged source again rather than choosing one side's `.so`.
- Depends on: none.
