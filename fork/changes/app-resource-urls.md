# The app's Java resources are its APKs', by a device's URLs

- PR: #28, on thuongtin/apksim
- Why: `getResource("/AndroidManifest.xml")` found the framework's manifest in the runtime's jar, and the app's own files
  had `apksim:` URLs. A device answers `jar:file:/.../base.apk!/AndroidManifest.xml`, which an app cuts its APK's path
  out of before it has a Context; it opened the framework's jar and ended at launch.
- Behavior to keep:
  - App code's `getResource`, `getResources` and `getResourceAsStream` find the APKs' files before the runtime's.
  - Their URLs are `jar:file:<sourceDir or split>!/NAME`.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `resources`, the calls sent to `AppResources`
    - `runtime/src/main/java/dev/apksim/AppClasses.java`: `resource`, `resources`, `resourceAsStream`, `entryUrl`
    - `runtime/src/main/java/dev/apksim/AppCallbacks.java`: the protocol's name
    - `runtime/src/main/java/dev/apksim/DexLoading.java`: its URLs come from `AppClasses.entryUrl`
    - `docs/internals/translator-and-caches.md`: the entry about it
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/AppResources.java`: the answers
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/AppResourcesTest.kt`: the test
    - `testapks/composeapp/app/src/androidTest/resources/dev/apksim/composeapp/beside.txt`: a file it reads
- Proof: `AppResourcesTest` in the test app, after `scripts/build.sh`:

  ```bash
  python3 scripts/instrument.py -e class dev.apksim.composeapp.AppResourcesTest \
    testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: #21, for changes in the same places. An app that asks from its `AppComponentFactory`'s or its
  Application's static initializer needs #24 too.
