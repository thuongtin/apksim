# An instance opens in a window that keeps its device's shape

- PR: #18
- Why: `apksim instance start` left every window waiting in the menu bar, and dragging an edge gave the app another
  resolution than the device the instance was created as.
- Behavior to keep:
  - `apksim instance start` and the manager's open action show the window at once, one or many, without taking the
    keyboard; `--window MODE` and `--headless` choose otherwise, and the manager has "open hidden".
  - Windows of open instances are at different places.
  - With `--lock-display` a resize scales the picture: `device` and what the app reads stay the same, clicks land where
    they are drawn, and the window takes the new shape after a rotation or a fold.
  - Without `--lock-display`, dragging an edge resizes the display, as upstream has it.
- Touches:
  - Upstream files changed:
    - `apksim`: options `--lock-display` and `--window-cascade`, also in the warm-launch list
    - `native/simwindow.m`: the "locked display" section, `cascadeOrigin`, and `lockDisplay` branches in the resize paths
    - `runtime/src/main/java/dev/apksim/SimWindow.java`: the two options before the window opens
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: `window WxH fill`
    - `scripts/launch-options.tsv`: the two options
    - `docs/internals/mac-window.md`: the two options
    - `docs/internals/control-commands.md`: `window WxH fill`
    - `docs/internals/scripts-docs-ci.md`: the check
    - `website/docs/devices-and-launch-options.md`: the two options
    - `website/pages/simulator-window.md`: `--lock-display`
  - New files of the fork:
    - `scripts/window-lock-check.py`
- Proof: on a Mac, the second with the test app built:

  ```bash
  python3 -B scripts/instance-check.py
  python3 scripts/window-lock-check.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: if upstream gives the window a fixed display or a place of its own, use that and drop the option.
  A new resize or zoom path in `simwindow.m` needs its `lockDisplay` case.
- Depends on: `instance-command.md`, `instance-manager.md`
