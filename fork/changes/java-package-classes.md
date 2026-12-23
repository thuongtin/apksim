# An app's classes in packages under `java`

- PR: #70, on thuongtin/apksim
- Why: a library whose sources lie one folder too high puts a class in a package such as `java.com.example`. ART refuses
  only what its boot class path has; HotSpot refuses the name from any loader but its own (`Prohibited package name`). A
  large chat app ended right after its first frame (exit 134).
- Behavior to keep:
  - HotSpot defines the class, under its own name, in a `PlatformClassLoader` of the app loader's own; its
    `Class.classLoader` and `ClassLoader.parent` lead to the app's loader. Nothing is renamed: JNI, `forName`,
    signatures, annotations and serialized objects use the same name.
  - The JVM's application loader gets another parent only when an APK's DEX files have a package under `java` that the JDK
    does not have. Every other app launches as before.
  - Such a class is the app's for `AppCallbacks.fromApk` and `SystemLimits`, and `AppClasses.enumConstant` looks at it.
  - `MappedClassPath` keeps an app's AOT cache jar (`/cache/cds/`) as a group of its own. Merged with the libraries, its
    classes that are not archived had the libraries' `CodeSource` and answered the JVM's loader.
  - `ALooper_forThread` throws the app's exception again after its last JNI call (from the review of #66; no test).
- Not done: an app's class in a package the JDK has (`java.util.Mine`) is not found; a proxy of a package-private
  interface or a lambda class of the JVM in such a package; `ProtectedCalls.platform` and `Exits.system` still take the
  prefix for the platform's; `ObjectInputStream.readObject` with only such classes and the platform's on the stack does
  not find the app's classes (`JVM_LatestUserDefinedLoader` steps over them); components and views with such a name have
  no test.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/AppClasses.java`: `claimJavaPackages`, `enumConstant`
    - `runtime/src/main/java/dev/apksim/dex/DexFile.java`: `javaPackages`, `firstTypeFrom`
    - `runtime/src/main/java/dev/apksim/DexLoading.java`, `LiveInstrumentation.java`, `SystemLimits.java`
    - `runtime/src/main/java/dev/apksim/MappedClassPath.java`, `AppCallbacks.java`: `isApkJar`
    - `native/alooper.c`
    - `scripts/test-aot-check.py`, `scripts/class-cache-key-check.py`, `testapks/loader-fixture/build.sh`
    - `testapks/library-fixture/`: a class in `java.com.example`, for the ordinary launch;
      `scripts/library-fixture-check.sh`
    - `docs/internals/translator-and-caches.md`, `docs/internals/launch.md`, `docs/internals/native.md`,
      `docs/internals/instrumentation-tests.md`, `docs/internals/test-app.md`, `docs/internals/scripts-docs-ci.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/JavaPackages.java`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/JavaPackageTest.kt` and
      `testapks/composeapp/app/src/androidTest/resources/java-package.properties`
    - `testapks/library-fixture/src/java/com/example/Misplaced.java`
    - `testapks/composeapp/app/src/androidTest/java/java/com/example/Widget.java` and
      `testapks/composeapp/plugin/src/main/java/java/com/example/Widget.java`
    - `testapks/loader-fixture/javapackagefixture.c` and its two built libraries
- Proof:

  ```bash
  APP=testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  TEST=testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
  python3 scripts/instrument.py "$APP" "$TEST" -e class dev.apksim.composeapp.JavaPackageTest
  python3 scripts/test-aot-check.py "$APP" "$TEST"
  scripts/library-fixture-check.sh --launch
  ```
- On upstream sync: it rests on JDK 24's internals (`BuiltinClassLoader.parent` and `ucp`, `ClassLoader.defineClass1`):
  run the proof after a change of the JDK. Drop this change when upstream passes the proof without it.
- Depends on: #66 (`hold` and `let_go` in `ALooper_forThread`).
