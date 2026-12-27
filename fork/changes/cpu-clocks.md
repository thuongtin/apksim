# CPU clocks of one thread or process

- PR: #141 on thuongtin/apksim
- Why: `pthread_getcpuclockid` was a stub, and `clock_gettime` answered the number Linux gives such a clock with CLOCK_MONOTONIC. A large
  video app's profiler ignores the first's result and reported a time that was no CPU time at all.
- Behavior to keep:
  - `pthread_getcpuclockid` and `clock_getcpuclockid` give Linux's numbers, and `clock_gettime` and `clock_getres` take them, worked out by hand too.
  - The clock of a thread that ended is EINVAL, not another clock's time.
  - A thread whose macOS id is past 2^28 (a Mac up for days) has a clock all the same, by a table (`clock_number`), and an
    ended thread's clock does not become another's.
- Not done: the clock of another process; a clock worked out by hand from a `gettid` past 2^28.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `cpu_clock`, `s_clock_gettime`, `s_clock_getres`; `native/devicepaths.c`: `apksim_thread_cpu`
    - `scripts/native-census.tsv`, `scripts/native-loader-check.sh`, `docs/internals/native.md`
    - `testapks/loader-fixture/libcfixture.c`, both `libloaderfixture.so` built from it, `NativeLoaderTest.kt`
  - New files of the fork: `scripts/native-cpuclock-check.c`, `scripts/native-highthreadids.c` (run by `native-loader-check.sh`)
- Proof: `NativeLoaderTest#aThreadsCpuClockCanBeRead`; `native-cpuclock-check.c` for ids past 2^28.
- On upstream sync: rebuild `libloaderfixture.so` rather than choosing one side's.
- Depends on: none.
