# The Mac's clipboard is never waited for

- PR: #188, on thuongtin/apksim
- Why: the app's main thread read the Mac's pasteboard and waited. An app that had only promised its data answered
  late, and `--anr-timeout` ended the running app.
- Behavior to keep:
  - No thread of the app or the window waits for NSPasteboard. Reads and writes are on queues of their own.
  - Contents are read only when the change count moved, and on their own only while the app is active. `paste`,
    `clipboard` and Cmd+V read when asked, with a 2 s deadline; `paste` fails without an answer.
  - A hung read is not repeated for the same contents, at most 4 hang, and a late answer never replaces a newer copy.
  - What was copied before launch stays on the Mac until paste, clipboard or Cmd+V asks for it. A headless or beamed instance still follows nothing.
- Touches:
  - Upstream files changed:
    - `native/simwindow.m`: the clipboard calls, Cmd+V, the active state
    - `runtime/src/main/java/dev/apksim/SimWindow.java`, `DeviceControls.java` (following the clipboard),
      `Host.java` (`paste` and `clipboard` are held in the command loop)
    - `scripts/build-native.sh`, `scripts/build-native-check.py`, `scripts/mac-input-queue-check.sh`,
      `scripts/window-surfaces-check.sh`: the new source file
    - `.github/workflows/ci.yml`: a step of `mac-native`
    - `docs/internals/mac-window.md`, `docs/internals/control-commands.md`, `docs/internals/scripts-docs-ci.md`,
      `website/pages/simulator-window.md`
  - New files of the fork: `native/macclipboard.m`, `native/macclipboard.h`, `scripts/mac-clipboard-check.sh`
- Proof: `scripts/mac-clipboard-check.sh` on a Mac.
- On upstream sync: keep every NSPasteboard call in `macclipboard.m`. Drop this change when upstream no longer waits.
- Depends on: none.
