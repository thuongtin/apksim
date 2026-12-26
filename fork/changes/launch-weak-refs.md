# Weak references last through an app's launch

- PR: none yet
- Why: ART avoids collections while an app launches; apksim's small young generation is collected dozens of times. A large
  video app registers a callback only through a `WeakReference`, finds it gone a second later and closes itself each
  time it is reopened.
- Behavior to keep:
  - What app code's `WeakReference`s refer to stays alive until 10 s after the first frame, the idle trim, memory
    pressure, 65,536 references or 60 s, whichever is first.
  - App code's own `System.gc()` and `Runtime.gc()` let go first, so they clear what they would on a device.
- Not done: weak references made by the framework and `WeakHashMap`, soft references, and a measurement of launch time and
  memory.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Main.java`: `main`
    - `runtime/src/main/java/dev/apksim/Host.java`: the first frame, the idle trim, the memory-pressure trim, the
      once-a-second check
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `emitInvoke`
    - `runtime/src/main/java/dev/apksim/dex/TranslatorCheck.java`
    - `testapks/translator-fixture/build.sh`
    - `scripts/class-cache-key-check.py`: `ALLOWED`
    - `docs/internals/translator-and-caches.md`
  - New files of the fork: `runtime/src/main/java/dev/apksim/LaunchRefs.java`,
    `testapks/translator-fixture/weak-refs/Checks.java`, `testapks/translator-fixture/weak-refs.dex`
- Proof:

  ```bash
  scripts/check-translator.sh
  ```
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: none.
