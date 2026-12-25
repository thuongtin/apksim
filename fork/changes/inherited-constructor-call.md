# A constructor call on a class that only inherits the constructor

- PR: #57, on thuongtin/apksim
- Why: optimizers leave out a constructor that only passes its arguments on, and calls still name the class. ART finds the
  superclass's; HotSpot throws NoSuchMethodError. A large messaging app stopped at its start with it (exit 10), and has
  19,315 such references.
- Behavior to keep:
  - `invoke-direct X.<init>` where X does not declare it is written with the closest superclass that does, for `new` and
    `super(...)`, over all the app's DEX files.
  - The way up stops at the first class the runtime or the framework has: APKs carry stubs of those without constructors.
  - Looking whether the runtime has a class never translates the app's (`AppClasses.PAST_APKS`).
  - `ClassHash` covers the class found, so a pack of another build is not reused when it moved.
- Held by a test: the way up, the platform's stubs and `ClassHash`, all in the proof (#65). Not held by one:
  `AppClasses.PAST_APKS`; without it a launch only translates classes it does not need.
- Not done: JNI's `GetMethodID` of an inherited constructor, and a method handle of one (`invoke-constructor`). The
  handle's owner is also the class it makes: do not replace it as the call's is.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/Hierarchy.java`: `isApps`, `isRuntimes`, `constructorOwner`
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java` (`emitInvoke`), `DexFile.java` (`declaresMethod`),
      `ClassHash.java`, `EnumNames.java`
    - `runtime/src/main/java/dev/apksim/AppClasses.java`: `isRuntimes` and the hierarchy's two new questions
    - `runtime/src/main/java/dev/apksim/dex/TranslatorCheck.java`: knows the runtime's classes, compares hashes
    - `scripts/check-translator.sh`, `scripts/link-check.java`, `scripts/class-hash-check.java`,
      `scripts/bouncy-castle-check.java`, `testapks/translator-fixture/build.sh`
    - `docs/internals/translator-and-caches.md`, `docs/internals/instrumentation-tests.md`
  - New files of the fork:
    - `testapks/translator-fixture/src-inherited-constructor/`, `testapks/translator-fixture/inherited-constructor/`
- Proof:

  ```bash
  scripts/check-translator.sh
  ```
- On upstream sync: a new implementation of `Hierarchy` answers `isApps` and `isRuntimes`. Drop this change when upstream
  passes the proof without it (the fixture stays).
- Depends on: none.
- Upstream 0.106.0 (merged at b981cb81) has its own version (`constructorOwner` in `MethodTranslator`). Not taken: the
  fork's covers its `elided-init.dex` fixture, which `check-translator.sh` now runs too.
