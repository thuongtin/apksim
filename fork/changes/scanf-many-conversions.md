# scanf and JNI's calls take as many arguments as they are given

- PR: #43, on thuongtin/apksim
- Why: the Mac's shim handed at most 12 pointers on to the host's scanf. A format with more conversions wrote through
  whatever followed them: a library that reads a UUID byte by byte, 16 of them and a `%n`, ended the process as it started.
- Behavior to keep:
  - On a Mac `sscanf`, `fscanf`, their `v` forms and the wide ones pass on every argument the format stores through. A
    suppressed conversion, a `%%` and a `%` inside a set take none.
  - So does JNI's `Call*Method(...)` and `NewObject(...)`: up to 255 arguments, the most a method takes. It was 64.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `scan_targets`, `SCAN`, `impl_sscanf`, `impl_fscanf`
    - `testapks/loader-fixture/libcfixture.c`: `check_variadics`, `check_long_call`
    - `native/jnibridge.c`: `MAX_ARGS`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/LoaderFixture.kt`: `many`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: `nativeCodeCallsAMethodOfAHundredArguments`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/libloaderfixture.so`:
      the fixture, built again
    - `docs/internals/native.md`: "Variadic functions on the Mac"
- Proof: `scripts/native-loader-check.sh`, whose `NativeLoaderTest.variadicFunctionsReadTheirArguments` and
  `nativeCodeCallsAMethodOfAHundredArguments` run the cases
- On upstream sync: when upstream's scanf no longer has a fixed number of arguments, take its version. Build the fixture from the merged
  source again rather than choosing one side's `.so`.
- Depends on: none.
