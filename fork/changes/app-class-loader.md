# The app's classes say the app's loader, and a loader put in its place is asked

- PR: #55 and #59, on thuongtin/apksim
- Why: `SomeClass.class.getClassLoader()` was the JVM's application loader, which has no `pathList`, and
  `ClassLoader.class.getDeclaredField("parent")` threw. An app that unpacks its own code reads the first and sets the
  second, to have its own loader asked for the classes its APK lacks. Two such apps ended at launch.
- Behavior to keep:
  - `getClassLoader()` of a class of the app's, called by the app's code, is the object `Context.getClassLoader()` answers.
    So is `Thread.getContextClassLoader()`, unless the thread was given another; JDK code still sees the JVM's.
  - `ClassLoader.parent` is there for reflection, and a loader set there or among the shared libraries' loaders is asked
    for what the APKs lack, whether the class is asked by name, through the app's loader or by code that names it.
  - `DexFile.loadClass(name, appLoader)` defines the class beside the app's own.
  - Two threads asking at once get one class and do not wait for each other, whichever locks the app's loader has.
  - A `DexFile` open only to be listed is still freed by `close()`.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/AppLoader.java`: one loader for the process, `ofApp`, `beyond`, `define`, `named`
    - `runtime/src/main/java/dev/apksim/AppClasses.java`: `open` asks them, `sibling` and `definition` see those files
    - `runtime/src/main/java/dev/apksim/DexLoading.java`: `defineClassNative` for the app's loader, files opened for none
    - `runtime/src/main/java/dev/apksim/AppBinding.java`: `boundApk`
    - `runtime/src/main/java/dev/apksim/AppResources.java`: the app's loader counts as the app's
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: the calls sent to `AppClassLoaders`
    - `runtime/src/main/java/dev/apksim/dex/ArtAccess.java`: the field `parent`
    - `runtime/src/main/java/dev/apksim/dex/ArtFields.java`: `hidden`
    - `apksim`: `-XX:+AllowParallelDefineClass`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DexLoadingTest.kt`: eight tests
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`,
      `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/AppResourcesTest.kt`: the JVM's loader, which
      `getClassLoader()` no longer gives them, taken by reflection
    - `docs/internals/translator-and-caches.md`: the entry about it
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/AppClassLoaders.java`: the answers
    - `testapks/composeapp/plugin/src/main/java/dev/apksim/plugin/patch/Beside.java`: a class the tests find, and those named after it
    - `testapks/composeapp/plugin/src/main/java/dev/apksim/plugin/patch/BesideBase.java`: the same
    - `testapks/composeapp/plugin/src/main/java/dev/apksim/plugin/patch/BesideByName.java`: the same
    - `testapks/composeapp/plugin/src/main/java/dev/apksim/plugin/patch/BesideHelper.java`: the same
    - `testapks/composeapp/plugin/src/main/java/dev/apksim/plugin/patch/BesideLibrary.java`: the same
    - `testapks/composeapp/plugin/src/main/java/dev/apksim/plugin/patch/BesideListed.java`: the same
    - `testapks/composeapp/plugin/src/main/java/dev/apksim/plugin/patch/BesideRaced.java`: the same
- Proof: `DexLoadingTest` in the test app, after `scripts/build.sh`:

  ```bash
  python3 scripts/instrument.py -e class dev.apksim.composeapp.DexLoadingTest \
    testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: #28, for the calls to `AppResources` beside these.
- Upstream 0.106.0 (merged at b981cb81) has a smaller `getClassLoader()` change of its own (`AppLoader.of`, and a
  `Proxy.newProxyInstance` rewrite). Not taken: `AppClassLoaders` covers it, and `AppLoader.java` stays the fork's.
