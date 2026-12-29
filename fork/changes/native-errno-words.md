# Native code on the Mac gets bionic's words for errno

- PR: thuongtin/apksim, the pull request that adds this entry
- Why: `strerror`, both `strerror_r`, `perror` and `%m` gave macOS's words ("Undefined error: 0" for errno 0), or
  printed `%m` as it stands.
- Behavior to keep:
  - Every one of them says bionic's words for Android's number, "Unknown error N" otherwise, with bionic's return value,
    buffer and errno for a short buffer.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `bionic_strerror_r`, `%m` in `a_format`, `warn_text`, `s_gnu_strerror_r`, `s_perror`
    - `native/bionic_libc.c`: `l_strerror_r`
    - `native/elfloader.h`, `scripts/native-census.tsv`, `native/native_census.h`
    - `scripts/native-loader-check.sh`, `docs/internals/native.md`
  - New files of the fork:
    - `testapks/loader-fixture/errnotext.c`: the check
- Proof: `scripts/native-loader-check.sh` (its "errno texts" step).
- On upstream sync: drop this change when upstream passes the proof without it.
