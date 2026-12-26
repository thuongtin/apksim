# Native code that makes its own system calls can have child processes

- PR: none yet, on thuongtin/apksim
- Why: a library with bionic linked into it crashed in its own `vfork` (it runs `popen`), on the null in the thread block's
  slot 1, and the `wait4` it had made before that was ENOSYS.
- Behavior to keep:
  - Slot 1 of a raw thread block points at the thread's id (16) and the process's (20), as bionic's `pthread_internal_t` has them; a forked child's are its own.
  - `clone` with SIGCHLD and no stack is a fork on the Mac; a thread, a namespace or a pidfd is ENOSYS. `execve` is real, and a program that is not there is ENOENT.
  - `wait`, `waitpid`, `wait4` and `waitid` answer as Linux's: ECHILD without such a child, Linux's signal numbers, 0xffff for one that goes on, Linux's `rusage` and `siginfo_t`.
  - `dup2` and `dup3` over 1 and 2 are done in a forked child, and only there.
  - `statx`, `inotify_*`, `times`, `setpgid`, `setsid` and `sched_getparam` are answered as raw calls.
- Touches:
  - Upstream files changed:
    - `native/rawsyscalls.c`: `Block`, `raw_thread_ids`, `init`, `clone_child`, `calls[]` and `linux_syscall`
    - `native/bionic_sys.c`: the wait functions, `s_statx`, `rusage_d2a`
    - `native/bionic_common.c`, `native/bionic_signals.c`, `native/elfloader.h`: `bionic_in_child`, `bionic_keeps_output`, `bionic_signal_to_android`
    - `native/devicepaths.c`: `forked_thread`
    - `native/native_census.h`, `scripts/native-census.tsv`: the rows of those names
    - `testapks/loader-fixture/rawfixture.c`, `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: `children`, `ownPopen`, `moreCalls`
    - `docs/internals/native.md`: "Libraries that make their own system calls"
- Proof: `scripts/native-loader-check.sh`
- On upstream sync: keep whichever side answers a system call; the three tests decide. Drop it when upstream has them.
- Depends on: none
