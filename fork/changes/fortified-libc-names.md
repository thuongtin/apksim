# More libc names: FORTIFY's checked calls, process-shared locks and thread cleanup

- PR: #49, on thuongtin/apksim
- Why: an app's Cronet crashed or failed at its first disk cache write (`__pwrite64_chk` is not supported), and LMDB could not
  open its database without `pthread_mutexattr_setpshared`. Native code built with FORTIFY calls the checked names.
  A cleanup function pushed with `pthread_cleanup_push` never ran, so the lock it was to release stayed held.
- Behavior to keep:
  - `ppoll` and the checked names of `poll`, `ppoll`, `pread64`, `pwrite64`, `readlinkat`, `recvfrom`, `sendto`, `getcwd`,
    `umask`, `mempcpy`, `memrchr` and `stpncpy` do the call after bionic's size check, which aborts.
  - `pread`, `pwrite` and `getcwd`, by each of their names, leave a failure's errno where a caller already has its address.
  - `funopen64` and `pthread_gettid_np` answer on a Mac.
  - The `pshared` attributes of mutexes, conditions and read-write locks keep the value set, and refuse any but bionic's two.
  - `pthread_cleanup_pop` runs its function when asked to, and `pthread_exit` those that are left, the last first.
- Touches:
  - Upstream files changed:
    - `native/bionic_common.c`: the checked names, and the cleanup functions
    - `native/devicepaths.c`: a thread's number, for `pthread_gettid_np`
    - `native/bionic.c`: the attributes, and the names only a Mac lacks
    - `native/bionic_libc.c`: `pread`, `pwrite` and `getcwd`
    - `native/native_census.h`: generated from the census
    - `scripts/native-census.tsv`: a row for each name
    - `docs/internals/native.md`: the entries about them
    - `testapks/loader-fixture/loaderfixture.c`: `fortifiedIo`, `pshared` and `cleanup`
    - `testapks/loader-fixture/libcfixture.c`: `cookieStream`, for `funopen64`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so`: the fixture, built
    - `testapks/composeapp/app/src/main/jniLibs/x86_64/libloaderfixture.so`: the fixture, built
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/LoaderFixture.kt`: its two calls
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: the tests
  - New files of the fork: none
- Proof: `NativeLoaderTest` in the test app, after `scripts/build-native.sh`, and `python3 scripts/native-census.py`:

  ```bash
  python3 scripts/instrument.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk \
    testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.NativeLoaderTest
  ```
- On upstream sync: when upstream adds one of these names, keep upstream's and drop the fork's, if the proof still passes.
