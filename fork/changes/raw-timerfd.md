# A native library's own system call can make a timer

- PR: #33, on thuongtin/apksim
- Why: the shim has `timerfd_create` and `timerfd_settime`, but a library that makes the system call itself got ENOSYS for
  both. Chromium's network stack does so and ends the process when it gets no timer: a large app stopped at its start.
- Behavior to keep:
  - On a Mac a raw `timerfd_create` and `timerfd_settime` answer as the imported functions do: the timer fires, epoll sees
    it, reading it gives the count, and a descriptor that is no timer gives EINVAL.
  - So do a raw `sched_getscheduler`, `sched_get_priority_max` and `sched_get_priority_min`.
- Touches:
  - Upstream files changed:
    - `native/rawsyscalls.c`: five rows of `calls[]`
    - `testapks/loader-fixture/rawfixture.c`: the `timer` and `policies` checks
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/librawfixture.so`, `testapks/composeapp/app/src/main/jniLibs/x86_64/librawfixture.so`:
      the fixture, built again
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: `rawTimerfd`, `rawSchedulingPolicies`
    - `docs/internals/native.md`: "Libraries that make their own system calls"
- Proof: `scripts/native-loader-check.sh`, which runs `NativeLoaderTest`
- On upstream sync: when upstream has rows 85, 86, 120, 125 and 126, take its table. Build the fixture from the merged source again
  rather than choosing one side's `.so`.
- Depends on: none.
