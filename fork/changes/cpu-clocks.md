# CPU clocks of one thread or process

- PR: none yet, on thuongtin/apksim
- Why: `pthread_getcpuclockid` was a stub, and `clock_gettime` answered the number Linux gives such a clock with CLOCK_MONOTONIC. A large
  video app's profiler ignores the first's result and reported a time that was no CPU time at all.
- Behavior to keep:
  - `pthread_getcpuclockid` and `clock_getcpuclockid` give Linux's numbers, and `clock_gettime` and `clock_getres` take them, worked out by hand too.
  - The clock of a thread that ended is EINVAL, not another clock's time.
- Not done: the clock of another process; a thread number past 2^28.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `cpu_clock`, `s_clock_gettime`, `s_clock_getres`; `native/devicepaths.c`: `apksim_thread_cpu`
    - `scripts/native-census.tsv`, `docs/internals/native.md`
    - `testapks/loader-fixture/libcfixture.c`, both `libloaderfixture.so` built from it, `NativeLoaderTest.kt`
  - New files of the fork: none
- Proof: `NativeLoaderTest#aThreadsCpuClockCanBeRead`, also with `APKSIM_TRANSLATE=libloaderfixture.so`.
- On upstream sync: rebuild `libloaderfixture.so` rather than choosing one side's.
- Depends on: none.
