# Give an app the shared library org.apache.http.legacy

- PR: #51, on thuongtin/apksim
- Why: a device gives Apache's HTTP client to an app whose manifest names the library, or that targets an SDK below 28.
  Without it a large video app ended before its first frame (`NoClassDefFoundError:
  org/apache/http/protocol/HttpRequestHandler`).
- Behavior to keep:
  - The library's classes come before the app's own and after the framework's.
  - An app that does not ask for the library does not see it.
  - The same classes run with the per-APK AOT cache as without it: a class of the library's stays out of that cache's jar.
  - Releases and the Linux image have `work/runtime/optional`.
- Not done: `android.test.base`, `android.test.mock` and `android.test.runner`, which a device gives by the same kind of
  rule (named in the manifest, or a target SDK of 29 or below): an app that uses one gets a `NoClassDefFoundError` here.
  Also `android.net.compatibility.WebAddress`, a class of this library's that is newer than the release the jar is taken
  from.
- Touches:
  - Upstream files changed:
    - `build.gradle.kts`: `legacyHttpJar`, the classes out of Android 5.1.1
    - `scripts/build.sh`: makes the runtime's jar
    - `runtime/src/main/java/dev/apksim/AppInfo.java`: `legacyHttp`, `LegacyHttpRule`
    - `runtime/src/main/java/dev/apksim/AppClasses.java`: `addLegacyHttp`
    - `runtime/src/main/java/dev/apksim/ApkAot.java`: `beforeApp`, and `OfflineHierarchy`'s order
    - `scripts/run-quick-checks.py`: the check
    - `scripts/ci-smoke.sh`: the check in the image
    - `scripts/docker-build.sh`: the jar in the image
    - `docker/Dockerfile`: the jar in the image
    - `scripts/package-release.sh`: a release needs the jar
    - `licenses/components.tsv`: its row, from which `scripts/notices.py --write` makes `THIRD-PARTY-NOTICES.md`
    - `docs/internals/translator-and-caches.md`: "Shared libraries"
    - `docs/internals/launch.md`: the per-APK AOT cache
    - `docs/internals/test-app.md`: the fixture
    - `docs/internals/scripts-docs-ci.md`: the script
  - New files of the fork:
    - `scripts/legacy-http.java`: rewrites the calls the JDK lacks, and checks the jar
    - `scripts/legacy-http-check.sh`: the check
    - `testapks/legacy-http-fixture/`: the three APKs, and their source
- Proof: `scripts/legacy-http-check.sh --launch`, after `scripts/setup.sh` (with its training: the check builds a
  per-APK AOT cache).
- On upstream sync: drop this change when upstream passes the proof without it.
