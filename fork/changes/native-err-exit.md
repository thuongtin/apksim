# err, errx, verr and verrx end the process as the app's exit does

- PR: #162, #165, on thuongtin/apksim
- Why: the four called the host's `exit`, past the shim's `exit`, so the library's destructors ran in the exit and a
  process whose destructor needed a lock the caller held never ended.
- Behavior to keep:
  - All four end the process through `s_exit`, from a Java thread and from a thread of the library's.
  - `warn`, `err` and their `v` forms write bionic's words for errno ("Success" for 0), not the Mac's.
- Touches:
  - Upstream files changed:
    - `native/bionic.c`: `impl_err` and `impl_errx`; `warn_text` and its `bionic_errors`
    - `testapks/loader-fixture/ndkthreadfixture.c`: the exit cases, and the `.so` files built from it
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/NdkThreadFixture.kt`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NdkThreadsTest.kt`
    - `scripts/native-loader-check.sh`, `scripts/ci-changes.sh`
    - `docs/internals/native.md`, `docs/internals/scripts-docs-ci.md`
  - New files of the fork:
    - `scripts/native-exit-check.sh`: the check
- Proof: `scripts/native-exit-check.sh APP.apk TEST.apk`, run by `scripts/native-loader-check.sh`.
- On upstream sync: drop this change when upstream passes the proof without it.
