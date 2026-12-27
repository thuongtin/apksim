# Classes load on an interrupted thread

- PR: none yet, on thuongtin/apksim
- Why: a file channel fails with `ClosedByInterruptException` on a thread whose interrupt is set. When such a thread of the
  app was the first to need a DEX file's class pack, the pack was called damaged and not read again: every class of that
  file was translated anew for the rest of the session. A `DexClassLoader` made there from a bare .dex file had no classes.
- Behavior to keep:
  - A class pack and a run-time .dex file are mapped whatever the thread's interrupt says, and the thread keeps it.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/ClassCache.java`: `map`, `Pack.open`
    - `runtime/src/main/java/dev/apksim/DexLoading.java`: `read`
    - `runtime/src/main/java/dev/apksim/ClassCacheSiblingsCheck.java`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DexLoadingTest.kt`
    - `docs/internals/translator-and-caches.md`
- Proof: `scripts/check-class-cache-siblings.sh` and `DexLoadingTest.anInterruptedThreadLoadsABareDexFile`.
- On upstream sync: drop it when upstream maps these files on an interrupted thread and both pass without this.
- Depends on: none.
