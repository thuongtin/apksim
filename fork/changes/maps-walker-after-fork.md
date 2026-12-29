# A forked child does not wait for its parent's walk of the memory map

- PR: #165 on thuongtin/apksim
- Why: with `--proc-maps`, a fork while another thread read `maps` or `smaps` left that thread written down as the walker
  in the child, where it does not exist, so every reading in the child waited 2 s for it.
- Behavior to keep:
  - A child forked during a walk of the memory map reads its own `/proc/self/maps` without waiting.
- Touches:
  - Upstream files changed:
    - `native/devicepaths.c`: `maps_walker`, reset in `forked_thread`
    - `testapks/loader-fixture/mapsfixture.c`: `forked`, and the `.so` files built from it
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/MapsFixture.kt`
    - `scripts/native-loader-check.sh`, `docs/internals/storage-and-device.md`
  - New files of the fork:
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/ProcMapsForkTest.kt`: the test
- Proof: `ProcMapsForkTest`, run by `scripts/native-loader-check.sh`.
- On upstream sync: drop this change when upstream passes the proof without it.
