# mkstemp64, mknod and mkfifoat

- PR: #141 on thuongtin/apksim
- Why: the Mac's shim lacked `mkstemp64` and `mkstemps64` and refused `mknod`, `mknodat` and `mkfifoat`. A large video app's archive library
  makes its temporary files with the first and unpacks an archive's special entries with `mknod`.
- Behavior to keep:
  - `mkstemp64` and `mkstemps64` are `mkstemp` and `mkstemps`, and all of them set the errno that code reads through an address it kept.
  - `mknod` makes a plain file or a FIFO, never over a name that is there; a device's file is EPERM, as an app gets.
- Not done: a socket's name by `mknod`. On Linux the call is the host's, so a run as root makes a device's file.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: the table; `native/bionic_sys.c`: `s_mknodat`, `s_mknod`, `s_mkfifoat`; `native/rawsyscalls.c`: call 33
    - `native/devicepaths.c`: `mkfifoat`
    - `scripts/native-devicepaths-check.c`, `scripts/native-loader-check.sh`: the check of it
    - `scripts/native-census.tsv`, `docs/internals/native.md`
    - `testapks/loader-fixture/libcfixture.c`, both `libloaderfixture.so` built from it, `NativeLoaderTest.kt`
  - New files of the fork: none
- Proof: `NativeLoaderTest#newFilesAndFifosAreMade`; `scripts/native-devicepaths-check.c` for a device path.
- On upstream sync: rebuild `libloaderfixture.so` rather than choosing one side's.
- Depends on: none.
