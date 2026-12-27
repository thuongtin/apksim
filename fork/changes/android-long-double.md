# Android's 128-bit long double on the Mac

- PR: #146 on thuongtin/apksim
- Why: Android's long double on arm64 is an IEEE quad in one vector register, macOS's is a double. Every `*l` function of libm and
  most of `fenv.h` was a missing import, whose stub answers 0.0; `strtold` kept 53 bits of 113 and `printf`'s `%Lf` wrote the low half of the number. A large video
  app's libraries import 63 of these names.
- Behavior to keep:
  - The `*l` functions, complex ones too, take and return whole quads and give bionic's own answers: they are its source.
  - `strtold`, `wcstold` and `%L` conversions are exact, honour the rounding mode and set ERANGE by a quad's limits.
  - `fenv_t` is Android's 8 bytes and `fexcept_t` as it is there; no function writes past the app's.
  - `sqrtl` stays upstream's (`bionic_libc.c`), not msun's: it raises `FE_INVALID`, and compiler-rt's arithmetic does not.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `a_format`, `a_scan`, `bionic_lookup`
    - `native/rawsyscalls.c`: `<sys/syscall.h>` for `SYS_gettid`, without which the Linux image does not compile
    - `native/bionic_libc.c`, `native/elfloader.h`, `scripts/build-native.sh`, `scripts/ci-changes.sh`, `scripts/compat-check.py`
    - `scripts/native-census.tsv`, `licenses/components.tsv`, `THIRD-PARTY-NOTICES.md`
    - `docs/internals/native.md`, `scripts-docs-ci.md`; `testapks/loader-fixture/build.sh`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`
  - New files of the fork:
    - `native/msun/`, `native/bionic_quad.c`, `scripts/build-msun.sh`, `licenses/android-libm.txt`
    - `testapks/loader-fixture/quadfixture.c`, `quadvalues.h`, `quadvalues.py`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/QuadFixture.kt`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libquadfixture.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/libquadfixture.so`
- Proof: `NativeLoaderTest#longDoubleFunctionsHaveAll128Bits`, `#theFloatingPointEnvironmentIsAndroids` and
  `#longDoublesAreReadAndPrintedExactly`.
- On upstream sync: keep `native/msun` as it is; take upstream's only if it too has whole quads. The census rows follow the tables.
- Depends on: nothing.
