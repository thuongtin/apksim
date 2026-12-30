# Native code gets Android's errno numbers, positional printf and errno names

- PR: #168, on thuongtin/apksim
- Why: many Mac errors had no entry in the Mac to Android table, so the app read the Mac's number as another error;
  `%2$s` printed as it stood; `%#m` and `strerrorname_np` were missing.
- Behavior to keep:
  - No Mac error number reaches native code as a different Android error, also one a pthread function returns.
  - A format without positions reaches the host as the app wrote it (rebuilding each conversion made printf 3x slower),
    except one with a `*` that takes no argument, which the host would read garbage for.
  - `native/` builds with macOS 15's SDK: no errno name it lacks.
  - Every printf-style function of the shim takes positional arguments as bionic does; `%n` aborts.
  - `%#m` and `strerrorname_np` give bionic's names.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `errno_a2d`, `errno_nearest`, `a_format`, `read_positional`, `bionic_strerrorname_np`, `s_rwlock_*`, `s_key_create`
    - `scripts/native-census.tsv`, `docs/internals/native.md`
    - `testapks/loader-fixture/libcfixture.c`, `loaderfixture.c`
  - New files of the fork:
    - `testapks/loader-fixture/errnotext.c`
- Proof: `scripts/native-loader-check.sh` ("errno texts" and `NativeLoaderTest.variadicFunctionsReadTheirArguments`).
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: native-errno-words.md
