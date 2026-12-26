# Weak references last through an app's launch

- PR: #128
- Why: ART avoids collections while an app launches; apksim's small young generation is collected dozens of times. A large
  video app registers a callback only through a `WeakReference`, finds it gone a second later and closes itself each
  time it is reopened.
- Behavior to keep:
  - What app code's `WeakReference`s refer to stays alive until 10 s after the first frame, a rise in memory pressure
    after it (from normal or the warning level) or 60 s, whichever is first. The idle trim of a still screen does not end
    it. At 65,536 references no more are held, and those held stay.
  - What was held is in the old generation by then, so a full collection follows: at the first still screen 30 s after
    the time ran out (a device's forced post-fork collection is 18-38 s after the fork), at once on a rise in memory
    pressure, which also ends that wait.
  - App code's own `System.gc()` and `Runtime.gc()` let go of them first, so they clear what they would on a device;
    what is referred to after that is held again while the launch lasts.
  - A test run (`--instrument`) holds nothing, and mocking libraries' code (`onHotSpot`) is left alone: MockK's
    dispatcher runs on the boot loader, which cannot see `LaunchRefs`.
- Not done: weak references made by the framework, `WeakHashMap` or reflection, and soft references; a cap by bytes;
  the 60 s while the app blocks the main thread; a full collection for a screen that never stands still.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Main.java`: `launch`
    - `runtime/src/main/java/dev/apksim/Host.java`: the first frame, the memory-pressure trim, the once-a-second check,
      a comment at the idle trim,
      `Memory.collectAtNextStill`, `Memory.collectDue`
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `emitInvoke`
    - `testapks/translator-fixture/build.sh`
    - `scripts/run-quick-checks.py`: `CHECKS`
    - `docs/internals/translator-and-caches.md`
  - New files of the fork: `runtime/src/main/java/dev/apksim/LaunchRefs.java`,
    `testapks/translator-fixture/weak-refs/Checks.java`, `testapks/translator-fixture/weak-refs.dex`,
    `scripts/launch-refs-check.sh`, `testapks/launch-refs-fixture/`
- Proof:

  ```bash
  scripts/check-translator.sh
  scripts/launch-refs-check.sh
  ```
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: none.
