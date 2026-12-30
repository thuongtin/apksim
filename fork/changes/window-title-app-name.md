# The window is titled by the app's name, not the file's

- PR: #170, on thuongtin/apksim
- Why: the title, and everything in macOS that reads it, said `studio.xapk - Pixel...`.
- Behavior to keep:
  - The app's label in the device's language, then the instance's name, following a locale change; the file's name only
    without a label. A name with an emoji does not crash the window.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Main.java`, `DeviceControls.java`, `SimWindow.java`, `FlightRecorder.java`,
      `MacIdentity.java`: `windowName`, `window title`
    - `native/simwindow.m`: `titleString`, `nativeWindowTitle`
    - `scripts/mac-identity-check.py`
- Proof: `scripts/mac-identity-check.py`.
- On upstream sync: a new place that titles the window takes `MacIdentity.windowName`.
- Depends on: none.
