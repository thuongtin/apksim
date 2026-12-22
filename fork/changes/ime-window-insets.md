# The keyboard's insets belong to the window that has the input

- PR: #43, on thuongtin/apksim. The code is upstream's open pull request
  [1151](https://github.com/aglose/apksim/pull/1151), its author kept.
- Why: `View.getWindowVisibleDisplayFrame` answered with the whole display, the navigation bar and the keyboard included,
  and apps measure it to find the keyboard. The keyboard's insets also went to the topmost window, so a dialog opened
  while the keyboard was up, or a popup over an editor, left them on the wrong one.
- Behavior to keep:
  - `getWindowVisibleDisplayFrame` is the window's frame without the bars and without the keyboard while it is up.
  - The insets are on the window that takes keys (`Host.keyTarget`). They move with it when an editor opens over another
    with the keyboard up, and leave the window underneath; a popup that takes no focus does not get them.
  - Back hides the keyboard first, then closes the dialog.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SoftKeyboard.java`: `tick`, `dismiss`, `request`, `controller`
    - `scripts/relocate-libs.java`: `patchShadowView` removes the shadow's `getWindowVisibleDisplayFrame`
    - `scripts/agent-controls-check.py`: the steps on `apksim://dialogs?ime=1`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DialogsActivity.kt`: `?ime=1`
    - `docs/internals/control-commands.md`, `docs/internals/robolectric-overrides.md`, `docs/internals/scripts-docs-ci.md`
    - `website/pages/automation.md`
- Proof: after `scripts/build.sh`, with the test app running under `--control 7400`:

  ```bash
  python3 scripts/agent-controls-check.py 7400
  ```
- On upstream sync: drop this when upstream merges #1151, and take its version of every file above.
- Depends on: none.
