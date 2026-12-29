# The app has the device's exact pixels, and --data-slot names one slot

- PR: #4
- Why: a display whose dp do not come out whole (1080x2340 at 420 dpi, as the Galaxy A56 then was) was cut to 1078x2338 for the app while
  the window kept 1080x2340, and copying a frame read past its end: every windowed A56 crashed. And a caller that wants
  one known set of data could not ask for it: `--data-slots` takes the first free of a row.
- Behavior to keep:
  - DisplayInfo, DisplayMetrics, the window bounds and the frame have the device's own pixels at launch, turned, folded,
    in dark mode, with another font size, and after `device` and `size`.
  - A density is whole dpi: `--device 1280x800@1.33` gives the window and the app the same size.
  - `nativePresent` takes the frame's own size and copies no more than the frame has.
  - `--data-slot NAME` takes that slot and no other: exit status 12, before the app and before `--fresh`, when it is
    held; status 2 for a bad name or together with `--data-slots`; a restart of the app goes back into it, warm or cold.
- Touches:
  - Upstream files changed:
    - `apksim`: `--data-slot`, its check beside `--data-slots`, `-Dapksim.dataSlot` among the options allowed warm
    - `native/simwindow.m`: `nativePresent`
    - `runtime/src/main/java/dev/apksim/Device.java`: the constructor's whole dpi, `turned`, `sized`
    - `runtime/src/main/java/dev/apksim/DeviceProfile.java`: the same whole dpi, in the constructor and in the
      `WxHpx@Ndpi` form, for the presets and custom sizes upstream moved there
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: rotation, `device`, `size`, dark mode and font size set
      qualifiers through `DisplayPixels`
    - `runtime/src/main/java/dev/apksim/Exits.java`: `SLOT_HELD`
    - `runtime/src/main/java/dev/apksim/Host.java`: the first `setQualifiers` (upstream 1140 resizes the window after it), the
      slot at exit
    - `runtime/src/main/java/dev/apksim/HwRenderer.java`: `present` with the frame's size
    - `runtime/src/main/java/dev/apksim/Restarts.java`: a slot's name
    - `runtime/src/main/java/dev/apksim/ShadowSimUiAutomation.java`: rotation in a test
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: the first `setQualifiers`, and `forLaunch`
    - `runtime/src/main/java/dev/apksim/SimWindow.java`: `present`, `nativePresent`
    - `runtime/src/main/java/dev/apksim/Storage.java`: `namedSlot`, `awaitSlot`, `takeSlot`, `slotName`
    - `runtime/src/main/java/org/robolectric/shadows/ShadowSimDisplayManagerGlobal.java`: `withPixels`, `sameSize`
    - `scripts/ci-smoke.sh`: the two checks
    - `scripts/crawl.py`: refuses `--data-slot`
    - `scripts/crawl-check.py`: that it does
    - `scripts/launch-options.tsv`: the option's row
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/UiModeActivity.kt`: "display now"
    - `docs/exit-statuses.md`: 12
    - `docs/internals/mac-window.md`: the device's pixels
    - `docs/internals/storage-and-device.md`: the named slot
    - `website/docs/devices-and-launch-options.md`: `--data-slot`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/DisplayPixels.java`
    - `runtime/src/main/java/dev/apksim/AppDataSlot.java`: names the slot in the log (moved from `Host.java` by
      `data-folder-before-app.md`)
    - `scripts/data-slot-check.sh`
    - `scripts/display-size-check.py`
- Proof: with the test app built, `APK` being its `app-debug.apk`; `--window` is for a Mac:

  ```bash
  python3 scripts/display-size-check.py APK
  python3 scripts/display-size-check.py APK --window
  scripts/data-slot-check.sh work APK
  ```
- On upstream sync: a new caller of `setQualifiers` or `changeDisplay` for the default display goes through
  `DisplayPixels` (`rg -n 'setQualifiers\(|changeDisplay\(' runtime/src/main/java`). `nativePresent` keeps its width and
  height, whatever the caller believes. If upstream uses exit status 12 for something else, ours moves, and
  `scripts/instance.py` and `manager/` with it. Droppable in halves: the pixels when upstream's A56 passes the first two
  commands, the slot when upstream can name exactly one.
- Depends on: none
