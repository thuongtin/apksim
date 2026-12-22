# React Native timers under another package stay on the frame clock

- PR: #42, on thuongtin/apksim. The code is upstream's open pull request
  [1150](https://github.com/aglose/apksim/pull/1150), its author kept.
- Why: the translator puts the clock reads of `JavaTimerManager.createTimer` on simulated uptime, and knew the class only as
  `com.facebook.react`. An app that ships React Native moved to another package got host time there, so its timers were
  due at the wrong time, days away on a Mac that has been up that long.
- Behavior to keep:
  - In `createTimer` of any `<prefix>/react/modules/core/JavaTimerManager`, `System.nanoTime()` and the same prefix's
    `react/common/SystemClock.nanoTime()` read Android's uptime.
  - Any other class, method or wrapper, another copy's `SystemClock` included, still reads host time.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: the `createTimer` case beside `nanoTime`
    - `testapks/translator-fixture/src/fixture/Checks.java`: the relocated timer checks and the count of uptime reads
    - `testapks/translator-fixture/fixture.dex`, `testapks/translator-fixture/fixture-d8-debug.dex`: built again
    - `docs/internals/translator-and-caches.md`, `website/pages/limitations.md`
  - New files of the fork:
    - `testapks/translator-fixture/src/fixture/react/common/SystemClock.java`
    - `testapks/translator-fixture/src/fixture/react/modules/core/JavaTimerManager.java`
- Proof: after `scripts/build.sh`:

  ```bash
  scripts/check-translator.sh testapks/translator-fixture/fixture.dex
  scripts/check-translator.sh testapks/translator-fixture/fixture-d8-debug.dex
  ```
- On upstream sync: drop this when upstream merges #1150, and take its version of every file above. If only the fixture's
  sources merge, build both `.dex` files again with `testapks/translator-fixture/build.sh`.
- Depends on: none.
