# Native code on the Mac gets bionic's words for errno

- PR: #167, on thuongtin/apksim
- Why: `strerror`, both `strerror_r`, `perror` and `%m` gave macOS's words ("Undefined error: 0" for errno 0), or
  printed `%m` as it stands.
- Behavior to keep:
  - Every one of them says bionic's words for Android's number, "Unknown error N" otherwise, with bionic's return value,
    buffer and errno for a short buffer.
  - A number the library stores in errno reads back as itself (also Android's numbers that the Mac gives another error,
    as 62), and a host call that fails with that value of the Mac's still reads as Android's number for the Mac's error.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `bionic_strerror_r`, `%m` in `a_format`, `warn_text`, `s_gnu_strerror_r`, `s_perror`, `a2d_errno`, `d2a_errno`
    - `native/bionic_libc.c`: `l_strerror_r`
    - `native/elfloader.h`, `scripts/native-census.tsv`, `native/native_census.h`
    - `scripts/native-loader-check.sh`, `docs/internals/native.md`
  - New files of the fork:
    - `testapks/loader-fixture/errnotext.c`: the check
- Proof: `scripts/native-loader-check.sh` (its "errno texts" step).
- On upstream sync: drop this change when upstream passes the proof without it.
