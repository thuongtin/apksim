# Keys go through the window's input stages

- PR: #92, on thuongtin/apksim
- Why: a key went straight to the views, past ViewRootImpl's input stages, where a device moves the focus and finds
  shortcuts. In every app built with views Tab and the arrows did nothing and Ctrl+A and Ctrl+Z were lost: a password typed
  after Tab went on in the user name field in plain text, and a TV's remote did not get past the first text field. Keys also
  lacked the flags a device's keys have, which some apps read.
- Behavior to keep:
  - Tab, Shift+Tab and the arrows move the focus between views, and Ctrl+A, Ctrl+Z and the like act on the focused field.
    `onKeyPreIme`, unhandled key listeners, keyboard clusters and the fallback handler get their part.
  - A keyboard's arrow stays in a text field on a phone, a remote's leaves it on a TV (`TextView.doKeyDown`, by the source).
  - A key pressed on the Mac's keyboard has `FLAG_FROM_SYSTEM`, Back has `FLAG_VIRTUAL_HARD_KEY` too, and the `key`
    command's and `adb shell input`'s have no flags, as `input keyevent` on a device.
  - A key still goes straight to the views in a window without the window focus, for Back in an app opted in to platform
    back, and with `-Dapksim.touchMode=false`.
- Not done:
  - Keys a test injects (`UiAutomation.injectInputEvent`, `sendKeyDownUpSync`, Espresso's `pressKey`) in a test run: they
    go to the views as before.
  - Device id, scan code and repeats of a held key are not a device's, and Back that closes the soft keyboard is not shown
    to the app.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Host.java`: `sendKey`, `sendChar`, `commitText`, `keyboardEvent`, Back
    - `runtime/src/main/java/dev/apksim/SimWindow.java`: `TYPED`
    - `runtime/src/main/java/dev/apksim/TouchMode.java`: `left`
    - `native/simwindow.m`: `keyDown`
    - `scripts/ci-smoke.sh`: the check, and the gap its sign-in form meets
    - `docs/internals/host.md`, `docs/internals/control-commands.md`, `docs/internals/scripts-docs-ci.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/KeyDelivery.java`
    - `scripts/key-focus-check.py`
- Proof:

  ```bash
  ./apksim --headless --control 7400 testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk &
  python3 scripts/key-focus-check.py 7400
  ```
- On upstream sync: a new caller of `dispatchKeyEvent` in `Host` goes through `KeyDelivery.deliver`. Drop this change when
  upstream passes the proof without it.
- Depends on: none.
