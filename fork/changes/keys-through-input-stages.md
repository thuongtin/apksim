# Keys go through the window's input stages

- PR: #92, on thuongtin/apksim
- Why: a key went straight to the views, past ViewRootImpl's input stages, where a device moves the focus and finds
  shortcuts. In every app built with views Tab and the arrows did nothing and Ctrl+A and Ctrl+Z were lost: a password typed
  after Tab went on in the user name field in plain text, and a TV's remote did not get past the first text field. Keys also
  lacked the flags a device's keys have, which some apps read. And once a Tab moves the focus, a Tab inside a pasted text
  must not: the rest of a pasted password would go on in the next field.
- Behavior to keep:
  - Tab, Shift+Tab and the arrows move the focus between views, and Ctrl+A, Ctrl+Z and the like act on the focused field.
    `onKeyPreIme`, unhandled key listeners, keyboard clusters and the fallback handler get their part.
  - A keyboard's arrow stays in a text field on a phone, a remote's leaves it on a TV (`TextView.doKeyDown`, by the source).
  - A pasted text (Cmd+V, `paste`) goes into the field that has the focus and into no other, the Tabs in it as text. A Tab
    in `type`, `type64` and `adb shell input text` is the key.
  - A key pressed on the Mac's keyboard has `FLAG_FROM_SYSTEM` (0x8). The system's own Back (`back`, the navigation button,
    the back swipe, Escape) has 0x48, `FLAG_VIRTUAL_HARD_KEY` too, and 0x8 on a TV. The `key` command's and `adb shell
    input`'s keys have none, Back too, and an injected key keeps its own (`key NAME flags=N`, `UiAutomation`).
  - Every Back goes to the app's back callback first, whatever its flags; only ViewRootImpl's own callback, which sends a
    Back of 0x48, is passed over.
  - A key still goes straight to the views in a window without the window focus, for Back in an app opted in to platform
    back, and with `-Dapksim.touchMode=false`.
- Not done:
  - Keys a test injects (`UiAutomation.injectInputEvent`, `sendKeyDownUpSync`, Espresso's `pressKey`) in a test run: they
    go to the views as before.
  - A watch's Back has a phone's 0x48: AOSP does not say what a watch sends.
  - Line breaks in a pasted text are left out, as before.
  - Device id, scan code and repeats of a held key are not a device's, and Back that closes the soft keyboard is not shown
    to the app.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Host.java`: `sendKey`, `sendChar`, `commitText`, `sendsKeys`, `keyboardEvent`,
      `systemBackFlags`, `dispatchPredictiveBack`, the `key`, `paste` and `paste64` commands
    - `runtime/src/main/java/dev/apksim/SimWindow.java`: `TYPED`, `INJECTED`, `Event.flags`, `key`
    - `runtime/src/main/java/dev/apksim/AdbShell.java`: `input keyevent BACK` is `key BACK`
    - `runtime/src/main/java/dev/apksim/ShadowSimUiAutomation.java`: `injectInputEvent`, `performGlobalAction`
    - `runtime/src/main/java/dev/apksim/FlightRecorder.java`, `Replay.java`: a key's flags, and which text was pasted
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: `window key`
    - `runtime/src/main/java/dev/apksim/CommandLog.java`, `ControlCheck.java`, `scripts/drive.py`, `scripts/ctl.py`,
      `scripts/control-echo-check.py`: the text of `paste64` stays out of logs
    - `native/simwindow.m`: `keyDown`, `nativeKey`
    - `scripts/adb-check.py`: `key_flags`
    - `testapks/composeapp/app/src/main/AndroidManifest.xml`: `KeysActivity`
    - `testapks/composeapp/uiserver/src/main/java/dev/apksim/uiserver/UiServer.java`: `key ... flags=N`, `global`
    - `scripts/ci-smoke.sh`: the check, and the gap its sign-in form meets
    - `docs/internals/host.md`, `docs/internals/control-commands.md`, `docs/internals/scripts-docs-ci.md`,
      `docs/internals/adb.md`, `docs/internals/test-app.md`, `docs/flight-recorder.md`, `website/pages/automation.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/KeyDelivery.java`
    - `scripts/key-focus-check.py`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/KeysActivity.kt`
- Proof: with a window the Mac's own keys are checked too, and `scripts/adb-check.py` checks the injected ones.

  ```bash
  ./apksim --window background --control 7400 --adb 5600 testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk &
  adb connect localhost:5600
  python3 scripts/key-focus-check.py 7400 --adb localhost:5600
  ```
- Beside it: a key that leaves touch mode is upstream's (`ShadowSimViewRootImpl.ensureTouchMode`), as is what moves a caret
  (its 1292). Its `Host.moveFocus` and `sendKeyEvent` (1246) were not taken: they do by hand, in `Host`, what ViewRootImpl's
  stages do here, and there is one way for a key.
- On upstream sync: a new caller of `dispatchKeyEvent` in `Host` goes through `KeyDelivery.deliver`. Drop this change when
  upstream passes the proof without it.
  Upstream's `Host.backInvoked` (701b4e72, shared with `TestActivities`) asks the callback; the fork's
  `dispatchPredictiveBack` keeps its own test that passes over ViewRootImpl's callback before calling it, and `key BACK`
  is taken for a Back there (`Host.isBack`). `scripts/key-back-check.sh APK` and `scripts/back-fixture-check.sh` pass too.
  Since upstream 1448 (f2bc7af08) an app that targets SDK 36 is opted in to platform back unless its manifest says
  otherwise, and then gets Back through its callback, not as a key, as on Android 16. The test app targets 36, so
  `KeysActivity` opts out (`android:enableOnBackInvokedCallback="false"`) to go on seeing each Back's flags.
- Depends on: none.
