# An app's own language does not recreate its activity when the display turns

- PR: none yet, on thuongtin/apksim
- Why: an app that sets its own language with `Resources.updateConfiguration` had an activity recreated at the second rotation or
  resize although its manifest says it handles them. One app's birthday screen then finished itself, and the app closed.
- Behavior to keep:
  - After `rotate`, a window resize, `size` and `UiAutomation.setRotation`, the activities are told only what a display changes:
    never the language, layout direction or font scale, and the night mode only for another device.
  - `locale`, `fontscale` and `appearance` still tell them what they changed.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: `displayDiff`, `displayChanged`
    - `runtime/src/main/java/dev/apksim/ShadowSimUiAutomation.java`: `setRotation`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/conformance/RotationConformanceTest.kt`
    - `docs/internals/host.md`
- Proof: `RotationConformanceTest#anAppsOwnLanguageDoesNotRecreateAnActivityThatHandlesRotation` fails without the change.
- On upstream sync: drop it when upstream passes that test.
- Depends on: none.
