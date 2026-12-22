# A nested class whose outer class does not list it

- PR: #21, on thuongtin/apksim
- Why: ART takes a class's word for what it is a member of; the JVM also wants the outer class to list it, which
  minifiers strip, and throws `IncompatibleClassChangeError` from `getSimpleName`, `getDeclaringClass` and its own
  reflection. A large app ended in its startup.
- Behavior to keep:
  - App code gets the outer class and the simple name the DEX file gives such a class, by a method reference as well.
  - Reflection inside the JDK on such a class, or on a field of its type, does not throw.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/ClassTranslator.java`: the form an unlisted member is written in; renamed members are listed
    - `runtime/src/main/java/dev/apksim/dex/DexFile.java`: `listsMember` and `membership`
    - `runtime/src/main/java/dev/apksim/dex/Hierarchy.java`: `listsMember`
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `ART_CLASSES`, the calls sent to `ArtClasses`
    - `runtime/src/main/java/dev/apksim/dex/TranslatorCheck.java`: tells `ArtClasses` where the fixture's classes are
    - `runtime/src/main/java/dev/apksim/AppClasses.java`: the class cache's question about it, `definitionOf` and `defined`
    - `runtime/src/main/java/dev/apksim/AppLoader.java`: `servedBy` and `served`, the added file a class of the app's loader came from
    - `runtime/src/main/java/dev/apksim/DexLoading.java`: `defineClassNative` says which file a class was taken from
    - `runtime/src/main/java/dev/apksim/LiveInstrumentation.java`: `Loader.classes`
    - `scripts/check-translator.sh`: runs the fixture
    - `scripts/class-cache-key-check.py`: why the new uses are outside the class cache's key
    - `testapks/translator-fixture/build.sh`: builds the fixture
    - `docs/internals/translator-and-caches.md`: the entry about it
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DexLoadingTest.kt`: the fixture in an instance, and a replaced class
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/upgrade/UpgResources.kt`: `testApk` is no longer private
    - `testapks/composeapp/app/src/androidTest/java/dev/apksim/plugin/patch/Replaced.java`: a member class the plugin replaces
    - `testapks/composeapp/app/build.gradle.kts`: the fixture as assets of the test APK
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/dex/ArtClasses.java`: ART's answers for app code
    - `testapks/composeapp/plugin/src/main/java/dev/apksim/plugin/patch/Replaced$Part.java`: the top-level class in its place
    - `testapks/translator-fixture/src-nested/`: the fixture's source
    - `testapks/translator-fixture/UnlistNested.java`: takes the members out of its outer class's list
    - `testapks/translator-fixture/nested-classes/`: the fixture
- Proof: after `scripts/build.sh`:

  ```bash
  scripts/check-translator.sh testapks/translator-fixture/nested-classes
  ```
- On upstream sync: drop this change when upstream's translator passes the proof without it (the fixture stays).
- Depends on: #14 (the class cache's hierarchy questions).
