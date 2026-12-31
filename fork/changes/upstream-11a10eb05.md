# Bring in upstream through 11a10eb05, with crashes, the network and intents as the fork keeps them

- PR: #176, on thuongtin/apksim
- Why: upstream's 52 commits add sound from `MediaPlayer`, `SoundPool` and `AudioTrack`, `PdfRenderer`, a phone home
  screen behind `--launcher`, `WebView` dialogs, service plugins, ART standbys and crash questions. The fork had changed
  many of the same places.
- Behavior to keep:
  - `MediaPlayer` opens no `http` or `https` URL for an app without the `INTERNET` permission. The app's other Java
    sockets still do not ask for it.
  - `MediaPlayer` (a resource or a URL) and `StorageStatsManager` ask for no Context with `getApplication()`: an app may
    call them from its Application's constructor or `attachBaseContext`, where that runs the constructor again.
  - Native code reads the `Build` fields of the simulated device as Java does (`SysProps.buildToNative` after the fork's
    `buildFields`).
  - A launch with `--env` or `APKSIM_PASS_ENV` takes no ART standby: its environment was fixed at its start.
    `scripts/art-sandbox-check.py` gives a waiting JVM its probes as `APKSIM_APP_ENV_SANDBOX_PROBES`, which the
    launcher keeps.
  - `--stop-standbys` ends ART standbys too, whose JVM names its socket `-Dapksim.art.standby`
    (`stop-standbys-by-name.md`).
  - `libartelf.dylib` is built with the sources the fork added to the bionic shim.
  - `intent` extras of the fork and upstream's `--watchface-apk` both reach the ART engine, and a test activity that gets
    no result is answered `RESULT_CANCELED`.
  - Enum names keep their field's type in the class hierarchy as `=field:type`: upstream's marker would read as the
    fork's enum form.
  - Another process of the app has the default process's display pixels, a folding Pixel's included
    (`DeviceControls.takeDisplay`): the fork makes a display with the `Device`'s own pixels.
  - One shadow for `JsResult` and `JsPromptResult` on both `WebView` engines, upstream's: the fork's `ShadowPlainJs*`
    did the same and are gone.
- Touches:
  - Upstream files changed:
    - `apksim`: the ART branch (`APKSIM_ART_SAID`, `art_warm`, the environment filter), the offer after a crash
    - `runtime/src/main/java/dev/apksim/video/MediaHttp.java`: the permission
    - `runtime/src/main/java/dev/apksim/DeviceIdentity.java`, `AppClasses.java`, `Host.java`, `DeviceControls.java`,
      `ActivityResults.java`, `Crashes.java`: both sides' code
    - `runtime/src/main/java/dev/apksim/video/ShadowSimMediaPlayer.java`, `runtime/src/main/java/dev/apksim/ShadowSimStorageStatsManager.java`,
      `runtime/src/main/java/dev/apksim/ServicePlugins.java`: no `getApplication()` before the app is made
    - `runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`: the fork's `isOwn` in upstream's new call
    - `native/assets.c`, `atrace.c`, `bionic.c`, `elfloader.c`, `apksim-client.c`, `jnistrings.h`: both sides' code
    - `scripts/build-native.sh`, `scripts/build-native-check.py`: the targets and invocations of both sides
    - `scripts/art-sandbox.sh`, `scripts/app-processes-check.sh`, `scripts/art-processes-check.py`, `scripts/ci-changes.sh`,
      `scripts/package-release.sh`, `scripts/run-quick-checks.py`, `scripts/art-sandbox-check.py`
    - `runtime/src/main/java/dev/apksim/SimRunner.java`, `runtime/src/main/java/dev/apksim/web/WebShadows.java`: the
      shadows of the fork that upstream's replace
  - New files of the fork:
    - `scripts/fork-media-net-check.py`, `testapks/media-net-fixture/AndroidManifest.xml`,
      `testapks/media-net-fixture/build.sh`, `testapks/media-net-fixture/media-net-fixture.apk`,
      `testapks/media-net-fixture/res/raw/tone.wav`,
      `testapks/media-net-fixture/src/dev/apksim/medianet/App.java`,
      `testapks/media-net-fixture/src/dev/apksim/medianet/Main.java`
    - `testapks/loader-fixture/stringfixture.c`,
      `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/StringFixture.kt`: the test of the dropped JNI
      strings entry
- Proof: after `scripts/build.sh`, `scripts/build-native.sh`, `scripts/build-art.sh` and `scripts/train.sh`,
  `scripts/fork-media-net-check.py`, `scripts/check-engine-default.sh`, `scripts/build-native-check.py`,
  `scripts/stub-census.sh`, `scripts/app-processes-check.sh`,
  `python3 scripts/art-check.py` (JDK 24), `python3 scripts/run-quick-checks.py -j 4` and the app suite
  (`scripts/instrument.py`), with `NativeLoaderTest.jniStringsAreUtf8OutsideTheBmp` and `NdkThreadsTest`.
- On upstream sync: drop the `INTERNET` check when upstream's `MediaHttp` asks for it itself.
- Depends on: `upstream-96cb7a050.md`, `no-crash-questions.md`, `simulated-phone-identity.md`, `app-environment.md`.
