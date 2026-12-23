# An app's data is cleared with the folders it made read-only

- PR: #84, on thuongtin/apksim
- Why: nothing can be deleted from a folder its owner may not write. An app that makes one in its data (Facebook Lite does)
  could not be opened with `--fresh` again (exit code 10), and `ctl.py erase` and `apksim instance delete` failed. On a
  device `installd` clears an app's data as root.
- Behavior to keep:
  - `--fresh`, `ctl.py erase`, `apksim instance delete`, `apksim maestro`, serve and the copies of
    `crawl.py --keep-data` delete such folders with the rest.
  - No link in the data is followed: what it names stays, and so do its rights. `ctl.py` and serve work
    through open folders, so that also a link put there meanwhile is not. `Storage` works by path.
- Not done:
  - Serve's clearing stops at a folder nobody may read (mode 000), and leaves what it had not come to yet with the slot's
    `.device`. Folders that can be listed go.
  - A slot whose own folder lacks its `x` (mode 600 or 000): `ctl.py erase` and `apksim instance delete` say it is in use.
  - An app that deletes its own files gets the error, as on a device.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Storage.java`: `clearDataDir`, `deleteTree`, `openFolders`
    - `runtime/src/main/java/dev/apksim/serve/SlotPack.java`: `clear`
    - `scripts/ctl.py`: `remove_tree`, `give_rights`
    - `scripts/instance.py`, `scripts/maestro.py`, `scripts/crawl.py` (`drop_copy`): they use it
    - `scripts/instance-check.py`, `scripts/crawl-data-check.py`, `scripts/run-quick-checks.py`
    - `docs/internals/storage-and-device.md`, `docs/internals/scripts-docs-ci.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/ClearDataCheck.java`
    - `scripts/check-clear-data.sh`
    - `scripts/python-names-check.py`
- Proof:

  ```bash
  scripts/check-clear-data.sh
  python3 scripts/python-names-check.py
  python3 scripts/crawl-data-check.py
  ```
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: none.
