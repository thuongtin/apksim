# Enum values in annotations are written by the constant's name

- PR: #14, on thuongtin/apksim
- Why: DEX stores an annotation's enum value as a field and ART reads the field; a class file stores the name the
  constant was constructed with, and the JVM looks that up. R8 renames the field and not the name, so an app shrunk by
  R8 failed with `EnumConstantNotPresentException` when it read such an annotation.
- Behavior to keep:
  - The value written is the constant's own name (`Enum.name()`), found by reading the enum's `<clinit>` and the
    constructors it calls, each in any DEX of the app; the field's name only when the `<clinit>` does not tell.
  - The class cache records the question, so a class is translated again when its enum's names change.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/ClassTranslator.java`: enum values in `readValue`
    - `runtime/src/main/java/dev/apksim/dex/DexFile.java`, `ClassHash.java`, `Hierarchy.java`, `TranslatorCheck.java`
    - `runtime/src/main/java/dev/apksim/AppClasses.java`: the look-up over all DEX files and its recorded answers
    - `scripts/link-check.java`, `scripts/translate-all.java`, `scripts/class-hash-check.java`: `Hierarchy.of(dexes)`
    - `scripts/check-translator.sh`, `scripts/EnumLookupCheck.java`, `testapks/translator-fixture/build.sh`
    - `docs/internals/translator-and-caches.md`, `docs/internals/instrumentation-tests.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/dex/EnumNames.java`
    - `testapks/translator-fixture/src-enum/`, `testapks/translator-fixture/enum-names/`
- Proof: after `scripts/build.sh`:

  ```bash
  scripts/check-translator.sh
  ```
- On upstream sync: `Hierarchy` has a second method here, so a lambda upstream adds for it becomes
  `Hierarchy.of(...)`. Drop this
  change when upstream's translator passes the proof without it (the fixture stays). The sync to e03403db brought
  upstream's own (`DexFile.enumName`, which reads the enum's `<clinit>` only and not the constructors it calls, and not an
  enum with constructor arguments or constant bodies). It was left out; its fixtures (`enum-name.dex`,
  `enum-name-r8.dex`, `scripts/EnumLookupCheck.java`) pass with the fork's `EnumNames`.
- Depends on: none.
