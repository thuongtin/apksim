# Instance commands stop when cancelled; the manager fits a narrow screen

- PR: #155 on thuongtin/apksim
- Why: a cancelled `restore` that was waiting for a push went on and overwrote the data; `delete` during a push left
  files behind; a `restore` that was cut short lost the folders' modes. In the manager the create sheet was cut on a
  screen on its side, and a long path hid an app's name.
- Behavior to keep:
  - SIGINT and SIGTERM stop `backup` and `restore` with exit code 130; before the exchange nothing has changed, during
    it the data is put back. A cancel of several ids names those already done.
  - `delete` takes `push.lock` (after `run.lock`, before the slot) and refuses after a short wait.
  - Recovery of a cut-short `restore` gives the folders their modes back.
  - `restore` works where a data folder cannot be listed as it is.
  - The create sheet is no wider than its screen; a suggestion's name is not cut for a long detail; a short detail and the
    count are not cut for a long name.
- Touches:
  - Upstream files changed: none.
  - New files of the fork: `scripts/instance.py`, `scripts/app_data.py`, `scripts/instance-check.py`, `manager/`,
    `docs/instances.md`, `docs/internals/manager.md`
- Proof: `python3 scripts/instance-check.py`, `swift test --package-path manager` (`SheetSizeTests`,
  `SuggestionRowTests`).
- On upstream sync: nothing of upstream's is touched.
- Depends on: none.
