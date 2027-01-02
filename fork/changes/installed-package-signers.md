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
  - The stand-in browser, documents app, storage provider and WebView are signed by `CN=apksim stand-in package`, never by the certificate of the
    package they stand in for.
  - `getPackageArchiveInfo` of a signed file (v1, v2 or v3) names its signer, with its public keys and scheme version, and is
    null for one whose content was changed, an installed package's own APK as well. Since the sync at b5c5db619 the
    package it names is the file's own, as on a device: upstream reads the file even when a package is installed from it.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`: the signers
    - `runtime/src/main/java/dev/apksim/InstallState.java`: no empty `signatures` for the stand-in browser and documents app
    - `runtime/src/main/java/dev/apksim/DeviceDocuments.java`: none for the storage provider's package (upstream 1230)
    - `scripts/crossapp-check.py`: the peer's signer, and a scroll to "Bind a private one", which that line and
      upstream's own new lines (1061) push below the fold
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/CrossAppActivity.kt`: the line it reads
    - `docs/internals/mac-window.md`, `docs/internals/robolectric-overrides.md`
  - New files of the fork:
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/InstalledPackageSignersTest.kt`
- Proof: after building the Compose test app:

  ```bash
  ./apksim --headless --instrument testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.InstalledPackageSignersTest testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: the verifier itself is upstream's (`runtime/src/main/java/dev/apksim/ApkSignatures.java`, upstream
  1122), which replaced the fork's own shadows for `SigningInfo` and `MemoryMappedFileDataSource` in the sync at
  2df2c139: register each of the two once in `SimRunner`'s `BASE_SHADOWS`. Keep the overrides in `ShadowSimPackageManager` and do not let an empty `signatures` array come
  back in `InstallState`: every new stand-in upstream adds there has one (its documents app, upstream 1197, did). Drop when upstream names a signer for every package and the test still passes.
- Depends on: `webview-engine.md`, whose `WebShadows.getCurrentWebViewPackage` names the signer too.
