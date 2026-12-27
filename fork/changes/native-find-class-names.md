# `findClass` from native code takes names with slashes

- PR: none yet, on thuongtin/apksim
- Why: ART's class loaders make a descriptor of the name, so "a/b/C" is found. The JDK's throw NoClassDefFoundError
  ("IllegalName"), which native code that expects ClassNotFoundException does not handle.
- Behavior to keep:
  - A name with slashes or brackets goes to `JniNames.find`: the loader's own files only, loaded already or not.
  - A dotted name, and a call that is not virtual, keep HotSpot's call.
- Touches:
  - Upstream files changed:
    - `native/jninames.h`, `runtime/src/main/java/dev/apksim/JniNames.java`
    - `testapks/loader-fixture/loaderfixture.c` and its libraries, `LoaderFixture.kt`, `NativeLoaderTest.kt`
    - `docs/internals/native.md`, `translator-and-caches.md`
- Proof: `NativeLoaderTest.findClassFromNativeTakesJniNames`
- On upstream sync: drop it when upstream's `jninames.h` answers `findClass` and passes the proof.
- Depends on: none.
