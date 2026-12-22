# scanf takes as many arguments as its format says

- PR: #43, on thuongtin/apksim
- Why: the Mac's shim handed at most 12 pointers on to the host's scanf. A format with more conversions wrote through
  whatever followed them: a library that reads a UUID byte by byte, 16 of them and a `%n`, ended the process as it started.
- Behavior to keep:
  - On a Mac `sscanf`, `fscanf`, their `v` forms and the wide ones pass on every argument the format stores through. A
    suppressed conversion, a `%%` and a `%` inside a set take none.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `scan_targets`, `SCAN`, `impl_sscanf`, `impl_fscanf`
    - `testapks/loader-fixture/libcfixture.c`: `check_variadics`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/libloaderfixture.so`:
      the fixture, built again
    - `docs/internals/native.md`: "Variadic functions on the Mac"
- Proof: `scripts/native-loader-check.sh`, whose `NativeLoaderTest.variadicFunctionsReadTheirArguments` runs the case
- On upstream sync: when upstream's scanf no longer has a fixed number of arguments, take its version. Build the fixture from the merged
  source again rather than choosing one side's `.so`.
- Depends on: none.
