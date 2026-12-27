# A theme follows a configuration change

- PR: none yet, on thuongtin/apksim
- Why: `AssetManager.nativeThemeRebase` did nothing. An activity that handles a configuration change itself (`uiMode`, a
  resize) kept the attributes its themes had looked up before it, so a DayNight theme stayed light in the dark. A large app
  asked for it hundreds of times after one resize of its window.
- Behavior to keep:
  - `Theme.rebase()`, and the framework's rebase when resources get another `ResourcesImpl`, look the theme's styles up
    again, in their order, in the asset manager they have now.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: a row in `BASE_SHADOWS`
    - `runtime/src/main/java/org/robolectric/res/android/CppAssetManager2.java`: `Theme.Rebase`
    - `docs/stub-census.tsv`: the method
    - `docs/internals/robolectric-overrides.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/ShadowSimAssetManager.java`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/ThemeRebaseTest.kt`
- Proof: `ThemeRebaseTest.aRebasedThemeFollowsTheConfiguration`.
- On upstream sync: drop it when upstream or Robolectric answers `nativeThemeRebase` and the test passes without this.
- Depends on: none.
