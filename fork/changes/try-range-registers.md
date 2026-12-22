# Try ranges hold only what their handler can read

- PR: #10
- Why: D8 lets the catch-all range of a `synchronized` block run over another path's `const-wide`, where the lock's
  register still holds a long. ART takes registers to a handler only from instructions that can throw; the JVM merges
  them from the whole range. A garbage collection with such a frame on the stack stopped the process with exit 134
  (`generateOopMap.cpp: fatal error: Rewriting method not allowed at this stage`).
- Behavior to keep:
  - An instruction that cannot throw is not covered by a try range when a register the handler reads holds something
    else there.
  - Instructions that can throw stay covered: the handler still runs for them, with the registers they had.
  - A class without such an instruction keeps the bytes it had before this change.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: new `uncover` and `pool`, and the writing of the
      exception table
    - `runtime/src/main/java/dev/apksim/dex/ClassTranslator.java`: the call that names the catch types first
    - `docs/internals/translator-and-caches.md`
  - New files of the fork:
    - `testapks/translator-fixture/try-range/Checks.smali`
    - `testapks/translator-fixture/try-range.dex`
- Proof: after `scripts/build.sh`:

  ```bash
  scripts/check-translator.sh testapks/translator-fixture/try-range.dex
  ```
- On upstream sync: keep the holes in the ranges whichever way upstream writes the table; without them the proof does not
  fail, it stops the JVM (exit 134). Drop this change when upstream's translator passes the proof without it (the fixture
  stays).
- Depends on: none.
