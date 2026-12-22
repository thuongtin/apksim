# Every installed package names a signer, and an archive's is verified

- PR: #13, on thuongtin/apksim
- Why: a device installs no package without a signer, so apps read `signingInfo` of a listed package without a null
  check. The stand-in browser had none, and a large app crashed on it at startup. Asking for the signer of a downloaded
  APK threw `IllegalAccessError`.
- Behavior to keep:
  - `getPackageInfo` (by name, and by name and version), `getInstalledPackages` and `getPackagesHoldingPermissions`,
    with int flags and with `PackageInfoFlags`, fill `signingInfo` for `GET_SIGNING_CERTIFICATES` and `signatures` for
    `GET_SIGNATURES`, for every installed package. Without those flags both fields stay null.
  - A signer a package was registered with is the one named, whichever of the two is asked for.
  - The stand-in browser and WebView are signed by `CN=apksim stand-in package`, never by the certificate of the
    package they stand in for.
  - `getPackageArchiveInfo` of a v2 or v3 signed file names its signer, with its public keys and scheme version, and is
    null for one whose content was changed, an installed package's own APK as well.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`: the signers
    - `runtime/src/main/java/dev/apksim/InstallState.java`: no empty `signatures` for the stand-in browser
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: two rows in `BASE_SHADOWS`
    - `runtime/src/main/java/dev/apksim/FrameworkFlattener.java`: the reason in one row of `JDK_LEFT`
    - `scripts/crossapp-check.py`: the peer's signer
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/CrossAppActivity.kt`: the line it reads
    - `docs/internals/mac-window.md`, `docs/internals/robolectric-overrides.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/health/ApkSignatures.java`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/InstalledPackageSignersTest.kt`
- Proof: after building the Compose test app:

  ```bash
  ./apksim --headless --instrument testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.InstalledPackageSignersTest testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: keep the overrides in `ShadowSimPackageManager` and do not let the empty `signatures` array come
  back in `InstallState`. Drop when upstream names a signer for every package and the test still passes.
- Depends on: `webview-engine.md`, whose `WebShadows.getCurrentWebViewPackage` names the signer too.
