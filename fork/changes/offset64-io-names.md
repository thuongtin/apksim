# preadv64, pwritev64 and epoll_pwait64 for native code

- PR: #78, on thuongtin/apksim
- Why: the Mac's shim had `preadv`, `pwritev` and `epoll_pwait` and not bionic's other names for them, so an import got a
  stub that fails. The same pull request gives `elf_load_for` its fifth argument on Linux, where `native/linux` had not
  compiled since #72.
- Behavior to keep:
  - The three names do what the ones without 64 do, and a failure's errno reaches the library.
  - `native/linux/jnibridge_linux.c` compiles: it calls `elf_load_for` as `native/jnibridge.c` does.
- Not done: `epoll_pwait64` on Linux, and the other `*64` names the census has as missing.
- Touches:
  - Upstream files changed:
    - `native/bionic_events.c`: rows of the table
    - `native/linux/jnibridge_linux.c`: `nativeLoad`
    - `scripts/native-census.tsv`
    - `testapks/loader-fixture/libcfixture.c`, and built from it
      `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libloaderfixture.so`,
      `testapks/composeapp/app/src/main/jniLibs/x86_64/libloaderfixture.so`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`
    - `docs/internals/native.md`
  - New files of the fork: none
- Proof:

  ```bash
  scripts/native-loader-check.sh
  ```
- On upstream sync: rebuild `libloaderfixture.so` rather than choosing one side's. Drop this change when upstream passes the proof without it. `preadv`,
  `pwritev` and their 64 names with errno are upstream's since the sync to e03403db (`s_preadv`, `s_pwritev` in
  `native/bionic.c`); the fork's `l_preadv` and `l_pwritev` went then.
- Depends on: none.
