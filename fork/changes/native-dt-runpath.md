# A library's DT_RUNPATH is searched

- PR: #69, on thuongtin/apksim
- Why: a library an app keeps in a folder of its own finds the ones beside it by its `DT_RUNPATH` (`$ORIGIN`). The loader
  looked only in the APK's folder, so a large messenger, which unpacks its libraries, ended in an `UnsatisfiedLinkError`.
- Behavior to keep:
  - What a library needs, and what it opens by a plain name, is looked for in its `DT_RUNPATH` after the loaded libraries and
    ahead of its class loader's folder and the APK's. The system libraries apksim implements stay apksim's.
  - Only entries that start with `$ORIGIN` or `${ORIGIN}` count: other folders are a device's or the building machine's.
  - A library without the entry is still refused when what it needs lies only beside it, as on a device.
- Touches:
  - Upstream files changed:
    - `native/elfloader.c`, `native/elfloader.h`: `origin_of`, `elf_in_runpath`, `Module.runpath`, `Module.origin`, the
      `DT_NEEDED` loop of `load_in`
    - `native/bionic_common.c`: `open_library`
    - `testapks/loader-fixture/build.sh`: builds the fixture
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: `aLibraryFindsOthersByItsRunpath`
    - `docs/internals/native.md`: a paragraph after `android_dlopen_ext`'s
  - New files of the fork:
    - `testapks/loader-fixture/runpathfixture.c`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/RunpathFixture.kt`
    - `testapks/composeapp/app/src/main/assets/runpath/`: `librunpath{part,late,none,user}.so` for both ABIs
- Proof: `NativeLoaderTest.aLibraryFindsOthersByItsRunpath` (`scripts/native-loader-check.sh`)
- On upstream sync: when upstream reads `DT_RUNPATH` itself, take its code if the test passes with it.
- Depends on: none.
