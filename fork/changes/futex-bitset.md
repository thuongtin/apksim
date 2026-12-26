# Futex waits for some bits, and deadlines across a sleeping Mac

- PR: #53, on thuongtin/apksim; additional regression coverage in #58
- Why: upstream's `FUTEX_WAIT_BITSET` and `FUTEX_WAKE_BITSET` (absl's locks, Rust's) ignore the bits, so a wake of one
  thread for one bit could go to a thread that waits for another, and the thread it was for slept on. A deadline that
  passed while the Mac slept was noticed late by as long as it slept.
- Behavior to keep:
  - `FUTEX_WAKE_BITSET` for all bits wakes one waiter when asked for one, and every waiter when asked for more. For some
    of the bits it wakes every waiter, because the bits a thread waits for are not kept. No bits
    is EINVAL, for both operations.
  - `FUTEX_WAIT_BITSET` reads the deadline's clock again after 5 s of its wait when 6 s or more are left, so it never waits
    6 s without a look.
- Touches:
  - Upstream files changed:
    - `native/rawsyscalls.c`: `futex`
    - `docs/internals/native.md`: what is done and not done of futexes
    - `testapks/loader-fixture/rawfixture.c`: `futex`, the cases for the bits, and `futexFar`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/librawfixture.so`: the fixture, built
    - `testapks/composeapp/app/src/main/jniLibs/x86_64/librawfixture.so`: the fixture, built
  - New files of the fork: none
- Proof: `NativeLoaderTest.rawFutexesWaitAndWake` in the test app, after `scripts/build-native.sh`, for the bits, and
  `aRawFutexWaitGoesOnToAFarDeadline` for a wait that goes on after the second look at the clock. A deadline that passes
  in the Mac's sleep has no test: it takes a Mac that sleeps.

  ```bash
  python3 scripts/instrument.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk \
    testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.NativeLoaderTest
  ```
- On upstream sync: the priority-inheritance operations beside it are upstream's (its 1166), which left the bits and the
  far deadline as they were. Keep upstream's `futex` once it wakes the thread a bit is for and looks at the clock again.
