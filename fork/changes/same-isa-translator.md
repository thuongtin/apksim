# Named libraries can run through a same-ISA translator (experimental, off by default)

- PR: #149, on thuongtin/apksim
- Why: some libraries check their own code bytes, use x18, or make raw system calls from places the loader's code patches
  cannot reach. Run from a translated copy, such a library keeps its file's bytes, and no Hypervisor guest is needed.
- Behavior to keep:
  - Off by default: without `--translate-library NAME` no library is translated and the loader patches code as before.
  - A named library's code stays as its file has it, readable and not executable; the copy is what runs.
  - The translator works on a stack of its own (32 bytes of the caller's), and asynchronous signals wait while it holds its lock.
  - No environment variable turns it on: a launch names the libraries, and an instance gets them from its own settings or
    from `KNOWN_APPS` in `scripts/instance.py`, for that package alone (`instance-app-settings.md`).
  - A full code cache ends the process with a message that says so.
  - A translated library's signal handler is entered through `DBT_ENTRY`, never by a fault in the handler's signal.
  - That handler is given the registers, sp and x18 of the guest instruction that faulted, and what it leaves in x18 stays.
  - x18 that a system instruction reads or writes (`mrs`, `msr`, `dc`, `ic`) is the guest's x18, never the register itself.
  - `mprotect` over a range that holds translated code, wherever it starts, never makes that code executable.
- Touches:
  - Upstream files changed:
    - `native/elfloader.c`, `native/elfloader.h`: `load_in`'s `translated` branches
    - `native/rawsyscalls.c`: `dbt_svc`, `on_fault`
    - `native/jnibridge.c`, `native/bionic.c`: `DBT_ENTRY` where app code is called; `mprotect`, `mmap` and threads
    - `native/aaudio.c`: `DBT_ENTRY` for the data callback
    - `native/opensles.c`, `native/jniclasses.h`: `DBT_ENTRY` for callbacks and for calls of the app's code
    - `runtime/src/main/java/dev/apksim/ElfLoader.java`: `nativeSetTranslated` before each load; `runtime/src/main/java/dev/apksim/AppProcesses.java`: `SHARED`
    - `scripts/build-native.sh`, `apksim`, `scripts/launch-options.tsv`: the source file and the option
    - `scripts/native-loader-check.sh`: the `*translated` runs
    - `docs/internals/native.md`: "Running a library through a translator (experimental)"
  - New files of the fork:
    - `native/dbt.c`, `native/dbt.h`
    - `experimental/dbt/build.sh`, `experimental/dbt/guest.c`, `experimental/dbt/host.c`
    - `testapks/loader-fixture/faultfixture.c`, `testapks/loader-fixture/faultcheck.c` (`scripts/native-far-check.sh`)
- Proof: `experimental/dbt/build.sh DIR && DIR/host DIR/guest.so` on a Mac with the NDK, then `scripts/native-loader-check.sh`.
- On upstream sync: a new place that calls or patches app code needs its `DBT_ENTRY` or its `translated` check. Drop it when
  upstream runs unmodified library code without a hypervisor.
- Depends on: `proc-self-maps.md` for the apps it was made for; the code does not need it.
