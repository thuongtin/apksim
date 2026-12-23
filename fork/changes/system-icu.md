# The device's ICU for native code

- PR: #74, on thuongtin/apksim
- Why: every Android app may open `libicuuc.so` and `libicui18n.so`, and large apps do for case folding, collation and
  SQLite. They were NULL to dlopen; a large messaging app called through the table that left empty (exit 134).
- Behavior to keep:
  - On a Mac both libraries open, and `u..._78` names get the functions of `/usr/lib/libicucore.dylib`. A name without the
    number, or with another, is undefined.
  - An app's or plugin's own libraries of those two names go first, for `DT_NEEDED` and `dlopen`.
  - `dlsym` on the handle of an app's own library finds the device's ICU only when that library, or one it needs, needs
    it.
  - Functions with an argument narrower than an int go through a wrapper that extends it (`NARROW` in `native/icu.c`).
  - Those with variable arguments or a `va_list` (`variadic` in `native/icu.c`) are undefined, not passed through.
  - ICU's default locale and time zone are Java's, given at each library load. `u_cleanup` does nothing.
- Not done: ICU's C++ classes, the NDK's `libicu.so`, Linux, the narrow result of an app's callback. The rest is in
  native.md "The device's ICU".
- Touches:
  - Upstream files changed:
    - `native/elfloader.c`: `is_system_lib`, `elf_system_lib`, `elf_group_needs`; `native/elfloader.h`:
      `ELF_SYSTEM_AFTER_APP`
    - `native/bionic_common.c`: `open_library` gives its handle for those too, `symbol` leaves ICU out for an app's handle
    - `native/bionic.c`: `bionic_lookup` asks `icu_lookup` before the census
    - `runtime/src/main/java/dev/apksim/ElfLoader.java`: `nativeSetIcuDefaults`
    - `scripts/build-native.sh`, `scripts/so-imports.py`, `scripts/native-census.py`, `scripts/native-census.tsv`,
      `scripts/native-loader-check.sh`
    - `testapks/loader-fixture/build.sh`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DexLoadingTest.kt`
    - `docs/internals/native.md`, `docs/internals/instrumentation-tests.md`
  - New files of the fork:
    - `native/icu.c`
    - `testapks/loader-fixture/icufixture.c`,
      `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/IcuFixture.kt`,
      `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libicufixture.so`,
      `testapks/composeapp/app/src/main/jniLibs/x86_64/libicufixture.so`
    - `testapks/loader-fixture/ownicufixture.c`, built into `testapks/composeapp/app/src/main/assets/ownicu`
- Proof:

  ```bash
  scripts/native-loader-check.sh
  ```
- On upstream sync: when upstream moves to a framework with another ICU, change `ICU_SUFFIX` and go through its headers
  for new narrow arguments. Drop this change when upstream passes the proof without it.
- Depends on: none.
