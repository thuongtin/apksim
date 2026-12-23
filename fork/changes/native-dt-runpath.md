# A library's DT_RUNPATH is searched

- PR: #69, on thuongtin/apksim; the class loader's order in #72
- Why: a library an app keeps in a folder of its own finds the ones beside it by its `DT_RUNPATH` (`$ORIGIN`). The loader
  looked only in the APK's folder, so a large messenger, which unpacks its libraries, ended in an `UnsatisfiedLinkError`.
- Behavior to keep:
  - What a library needs, and what it opens by a plain name, is looked for in its `DT_RUNPATH` after the loaded libraries and
    ahead of its class loader's folder and the APK's. The system libraries apksim implements stay apksim's.
  - Only entries that start with `$ORIGIN` or `${ORIGIN}` count: other folders are a device's or the building machine's.
  - In a class loader the app made, the loaded libraries are that loader's, and a library found by a `DT_RUNPATH` looks for
    others in the loader's folder, not in its own.
  - There too a library is known by its file's name; its `DT_SONAME` counts only for `android_dlopen_ext`.
  - A library without the entry is still refused when what it needs lies only beside it, as on a device.
- Touches:
  - Upstream files changed:
    - `native/elfloader.c`, `native/elfloader.h`: `origin_of`, `elf_in_runpath`, `Module.runpath`, `Module.origin`, the
      `DT_NEEDED` loop of `load_in`, whose `dir` is the folder of the class loader's libraries
    - `native/bionic_common.c`: `open_library`, with `elf_loaded_for` of `native/elfloader.c`
    - `.github/workflows/ci.yml`: `loader_re` knows the fixture's files
    - `testapks/loader-fixture/build.sh`: builds the fixture
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: `aLibraryFindsOthersByItsRunpath`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DexLoadingTest.kt`: the three class loader tests
    - `testapks/composeapp/plugin/src/main/java/dev/apksim/plugin/PluginNative.java`: `runpathSays`
    - `docs/internals/native.md`: a paragraph after `android_dlopen_ext`'s
  - New files of the fork:
    - `testapks/loader-fixture/runpathfixture.c`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/RunpathFixture.kt`
    - `testapks/composeapp/app/src/main/assets/runpath/`: `librunpath{part,late,first,last,deep,needs,renamed,asks,none,user}.so` for both ABIs
- Proof: `NativeLoaderTest.aLibraryFindsOthersByItsRunpath`, `DexLoadingTest.aLoadersLibraryOpensTheOneLoadedBeforeItsRunpaths`,
  `aLibraryFoundByRunpathFindsTheLoadersOthers` and `aLibraryIsNeededByItsFilesName` (`scripts/native-loader-check.sh`)
- On upstream sync: when upstream reads `DT_RUNPATH` itself, take its code if the test passes with it.
- Depends on: none.
