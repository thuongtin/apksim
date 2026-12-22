# apksim instance takes an app delivered as splits

- PR: #12
- Why: large apps come as `.xapk`, `.apks`, `.apkm` or a folder of APKs. `apksim FILE.xapk` ran those, and
  `apksim instance` and the manager refused them.
- Behavior to keep:
  - `apksim instance create`, `inspect` and `start` take a single APK, the three set types and a folder; the set is
    passed to the launch as it is, neither merged nor signed again.
  - Name, icon and package come from the set's base APK, read without aapt2, with sizes and counts capped.
  - The manager's file dialog and drop take the same types.
- Touches:
  - Upstream files changed:
    - `docker/Dockerfile`: `apk_info.py`
    - `scripts/docker-build.sh`: the same
    - `scripts/package-release.sh`: the same
  - New files of the fork:
    - `scripts/apk_info.py`
- Proof: the second command is for a Mac with Xcode:

  ```bash
  python3 -B scripts/instance-check.py
  swift test --package-path manager
  ```
- On upstream sync: which file of a set is the base, and what counts as a set, must stay as upstream's `Splits.java` and
  the launcher have them: when those change, change `apk_info.py`. Droppable with `instance-command.md`.
- Depends on: `instance-command.md`, `instance-manager.md`
