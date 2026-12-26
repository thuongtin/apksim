# Weak references last through an app's launch

- PR: none yet
- Why: ART avoids collections while an app launches; apksim's small young generation is collected dozens of times. A large
  video app registers a callback only through a `WeakReference`, finds it gone a second later and closes itself each
  time it is reopened.
- Behavior to keep:
  - What app code's `WeakReference`s refer to stays alive until 10 s after the first frame, the idle trim, memory
    pressure or 60 s, whichever is first. At 65,536 references no more are held, and those held stay.
  - App code's own `System.gc()` and `Runtime.gc()` let go of them first, so they clear what they would on a device;
    what is referred to after that is held again while the launch lasts.
  - A test run (`--instrument`) holds nothing.
- Not done: weak references made by the framework, `WeakHashMap` or reflection, and soft references.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Main.java`: `launch`
    - `runtime/src/main/java/dev/apksim/Host.java`: the first frame, the idle trim, the memory-pressure trim, the
      once-a-second check
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `emitInvoke`
    - `testapks/translator-fixture/build.sh`
    - `docs/internals/translator-and-caches.md`
  - New files of the fork: `runtime/src/main/java/dev/apksim/LaunchRefs.java`,
    `testapks/translator-fixture/weak-refs/Checks.java`, `testapks/translator-fixture/weak-refs.dex`
- Proof:

  ```bash
  scripts/check-translator.sh
  ```
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: none.
