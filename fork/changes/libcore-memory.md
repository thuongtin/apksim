# libcore.io.Memory reads and writes memory

- PR: #54, on thuongtin/apksim; additional regression coverage in #58
- Why: the natives of `libcore.io.Memory` had no shadow: a peek answered 0 and a poke wrote nothing, so code that finds the
  class by reflection (a large video app's) lost what it wrote, without an error.
- Behavior to keep: `peek*` and `poke*` read and write the process's memory at an address, with the bytes swapped when
  asked; `memmove` copies between `byte[]`s and direct buffers, overlapping ranges included.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: the shadow's row
    - `docs/stub-census.tsv`: the class's natives are answered
    - `docs/internals/robolectric-overrides.md`: what it does
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/FrameworkNativesTest.kt`: the tests
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/ShadowSimMemory.java`: the shadow
- Proof: `FrameworkNativesTest.libcoreMemory*` in the test app:

  ```bash
  python3 scripts/instrument.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk \
    testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.FrameworkNativesTest
  ```
- On upstream sync: when upstream shadows the class, keep upstream's if the proof still passes.
