# android_dlopen_ext, and the linker's __loader_ entrances

- PR: #40, on thuongtin/apksim
- Why: neither shim had `android_dlopen_ext`, which superpack (Meta's packed libraries) opens every library with, or the
  `__loader_dlopen` that crash reporters look up in `libdl.so`. Large apps ended in an `UnsatisfiedLinkError` or refused to start.
- Behavior to keep:
  - Without info it is `dlopen`; from a descriptor, at an offset in a file, and with `ANDROID_DLEXT_FORCE_LOAD` it loads a
    library of its own; the caller's descriptor stays open. Which library it is, the file and the offset say, not the path
    given with a descriptor; a second copy does not answer for the first one's name, nor for its functions: not to
    `RTLD_DEFAULT`, `RTLD_NEXT` or another library's imports. It finds its own itself.
  - The libraries a library from a descriptor needs or opens are looked for beside its caller, whatever path it was given.
  - Bionic's messages for unknown flags, an offset without a descriptor and an offset that is not page-aligned.
  - `dlsym` finds the `__loader_*` functions in `libdl.so`, and they act for the caller whose address they are given.
- Touches:
  - Upstream files changed:
    - `native/bionic_common.c`: `open_library` (what `s_dlopen` was), `open_ext`, `loader_dlopen`, `loader_dlvsym`
    - `native/elfloader.c`, `native/elfloader.h`: `elf_load_file`, `copy_out`, `loaded_in`, `loaded_file`, `Module.file_offset`,
      `Module.copy`
    - `native/bionic.c`, `native/linux/bionic_linux.c`: `__loader_dladdr`, `__loader_dl_iterate_phdr`
    - `testapks/loader-fixture/libcfixture.c`: `check_dlopen_ext`
    - `testapks/loader-fixture/onloadfixture.c`, `testapks/loader-fixture/build.sh`: `libonloadext.so`, `libonloadextuser.so`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/libloaderfixture.so`:
      the fixture, built again
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: `dlopenExtLoadsAsAsked`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DexLoadingTest.kt`: `aLibraryOpenedFromADescriptorFindsThoseBesideItsCaller`
    - `testapks/loader-fixture/pluginfixture.c`, `testapks/composeapp/plugin/src/main/java/dev/apksim/plugin/PluginNative.java`: what it calls
    - `testapks/composeapp/plugin/src/main/jniLibs/arm64-v8a/libonloadgrand.so`, `testapks/composeapp/plugin/src/main/jniLibs/arm64-v8a/libpluginfixture.so`,
      `testapks/composeapp/plugin/src/main/jniLibs/x86_64/libonloadgrand.so`, `testapks/composeapp/plugin/src/main/jniLibs/x86_64/libpluginfixture.so`: built again
    - `scripts/native-census.tsv`, `scripts/corpus-baseline.json`: they are there on both hosts
    - `docs/internals/native.md`: a paragraph after `dlopen`'s
  - New files of the fork:
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libonloadext.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/libonloadext.so`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libonloadextuser.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/libonloadextuser.so`
- Proof: `NativeLoaderTest.dlopenExtLoadsAsAsked` (`scripts/native-loader-check.sh`) and the `DexLoadingTest` case above
- On upstream sync: when upstream has its own `android_dlopen_ext`, take it if the fixture's check passes with it. Build the
  fixtures from the merged source again rather than choosing one side's `.so`.
- Not checked: on Linux a page of each library's file stays mapped, so that a new file does not get a deleted one's number and
  pass for that library (`elf_load_file`). That branch has only been through the NDK compiler's syntax check, never run.
- Depends on: none.
