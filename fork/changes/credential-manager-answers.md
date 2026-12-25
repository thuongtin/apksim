# Credential Manager answers as a phone with no credential provider

- PR: #7
- Why: Robolectric registers a proxy for the framework's "credential" service that never calls back. From API 34
  androidx's Credential Manager goes through that service, so an app's "Sign in with Google", passkey or saved-password
  request waited forever and its other ways to sign in stayed behind a spinner.
- Behavior to keep:
  - `CredentialManager.getCredential`, `prepareGetCredential`, `createCredential` and `clearCredentialState` each answer
    within seconds: get `TYPE_NO_CREDENTIAL`, create `TYPE_NO_CREATE_OPTIONS`, clear an error, prepare a handle whose
    get is `TYPE_NO_CREDENTIAL`.
  - The answer comes after the call has returned (from the `apksim-credential-binder` thread), never inside it.
  - A request that sets another app's origin, or the providers allowed to answer, throws `SecurityException` in an app
    without the permission for it.
  - Google Play services stays reported as missing: this change signs nobody in.
- Touches:
  - Upstream files changed:
    - `scripts/relocate-libs.java`: the body it writes for `ShadowServiceManager.addBinderService` ends in a call of
      `LazyBinderServices.register` where upstream has `Map.put`
    - `runtime/src/main/java/dev/apksim/LazyBinderServices.java`: new `register`, and "credential" in `simService`
    - `runtime/src/main/java/dev/apksim/SimServices.java`: the "credential" case in `binder`; `holds` and `require` are
      no longer private
    - `docs/internals/robolectric-overrides.md`: the "credential" entries in the list of services
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/CredentialService.java`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/CredentialServiceTest.kt`
- Proof: after `scripts/build.sh`, `scripts/train.sh` and
  `(cd testapks/composeapp && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest)`, all 7 tests pass, none
  skipped:

  ```bash
  ./apksim --instrument testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.CredentialServiceTest \
    testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: a conflict in `relocate-libs.java` is settled by keeping upstream's new code and writing the call of
  `register` in place of its `Map.put`; the build does not notice when it is lost, the tests do (a call goes
  unanswered).
  After a Robolectric or `android-all` upgrade, compare `CredentialService` with the new `ICredentialManager`: a method
  the interface gained would return its default and leave the caller waiting. Drop this change when upstream answers
  the "credential" service itself and the proof still passes on upstream's versions of the files above (the test stays).
- Depends on: none.
- Upstream 0.106.0 (merged at b981cb81, its 1369) answers the same requests with a shadow of `CredentialManager`
  (`EmptyServices.ShadowSimCredentialManager`). Not taken: it would answer before the request reaches the "credential"
  service, so `--google-sign-in` would never be asked. Its check is now part of the proof: `python3
  scripts/credentials-check.py` must end in "credentials-check: ok" with `CredentialService`.
