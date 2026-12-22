# Annotations are visible when their type has no @Retention

- PR: #16, on thuongtin/apksim
- Why: ART shows an annotation when the DEX file marks that use of it as visible at run time; the JVM asks the
  annotation's type, where no `@Retention` means CLASS, and hides it. Minifiers drop `@Retention` from annotation types,
  so `getAnnotation` gave null and an app that reads its own annotations stopped.
- Behavior to keep:
  - An annotation type of the app without `@Retention` is written with `@Retention(RUNTIME)`; one that has it keeps it.
  - An annotation the DEX file marks for the build only stays hidden.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/ClassTranslator.java`: `writeRuntimeRetention`, and what `writeAnnotations` returns
    - `testapks/translator-fixture/build.sh`: builds the fixture
    - `docs/internals/translator-and-caches.md`: the entry about it
  - New files of the fork:
    - `testapks/translator-fixture/src-retention/`: the fixture's source
    - `testapks/translator-fixture/annotation-retention.dex`: the fixture
- Proof: after `scripts/build.sh`:

  ```bash
  scripts/check-translator.sh testapks/translator-fixture/annotation-retention.dex
  ```
- On upstream sync: drop this change when upstream's translator passes the proof without it (the fixture stays).
- Depends on: none.
