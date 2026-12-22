# Give an app the shared library org.apache.http.legacy

- PR: #PRD, on thuongtin/apksim
- Why: a device gives Apache's HTTP client to an app whose manifest names the library, or that targets an SDK below 28.
  Without it a large video app ended before its first frame (`NoClassDefFoundError:
  org/apache/http/protocol/HttpRequestHandler`).
- Behavior to keep:
  - The library's classes come before the app's own and after the framework's.
  - An app that does not ask for the library does not see it.
  - Releases and the Linux image have `work/runtime/optional`.
- Touches:
  - Upstream files changed:
    - `build.gradle.kts`: `legacyHttpJar`, the classes out of Android 5.1.1
    - `scripts/build.sh`: makes the runtime's jar
    - `runtime/src/main/java/dev/apksim/AppInfo.java`: `legacyHttp`
    - `runtime/src/main/java/dev/apksim/AppClasses.java`: `addLegacyHttp`
    - `scripts/run-quick-checks.py`: the check
    - `scripts/ci-smoke.sh`: the check in the image
    - `scripts/docker-build.sh`: the jar in the image
    - `docker/Dockerfile`: the jar in the image
    - `scripts/package-release.sh`: a release needs the jar
    - `THIRD-PARTY-NOTICES.md`: its row
    - `docs/internals/translator-and-caches.md`: "Shared libraries"
    - `docs/internals/test-app.md`: the fixture
    - `docs/internals/scripts-docs-ci.md`: the script
  - New files of the fork:
    - `scripts/legacy-http.java`: rewrites the calls the JDK lacks, and checks the jar
    - `scripts/legacy-http-check.sh`: the check
    - `testapks/legacy-http-fixture/`: the three APKs, and their source
- Proof: `scripts/legacy-http-check.sh --launch`, after `scripts/setup.sh --no-train`.
- On upstream sync: drop this change when upstream passes the proof without it.
