# An instance runs from a copy of its APK that apksim keeps

- PR: #103
- Why: an instance named the file it was made from, so moving or deleting a download left a phone that did not open.
- Behavior to keep:
  - `create` copies the APK, or the set of splits, to `instances/.apks/SHA256/NAME` in the state folder and saves that path.
    On APFS it is a clone. Instances with the same content share one copy.
  - A copy is deleted only when no `instance.json` names it. There is no count: the files are read, with the lock
    `.apks/.lock` that `create` holds from before it looks for a copy until its `instance.json` is saved. While an
    `instance.json` cannot be read nothing is deleted.
  - A copying that fails or is cut short leaves no instance, and no copy that something could use.
  - A folder with an APK that is a link to nothing is not copied, as the copy would lack a split.
  - An instance whose app still runs keeps its copy: `set --apk` refuses it (`open`), also when only the app is left.
  - An instance from before gets its copy at `start`, or from the manager in the background. When that fails it opens from
    the original as before. When the original is gone it is refused with the code `no-apk`, and its data stays.
  - `set ID --apk APK` gives a closed instance another build of its app, or its lost file again. Another package is refused
    (`other-app`). The data, the identity and the backup stay.
  - An Android emulator does not install the app again only because the APK's place changed.
  - The manager shows an instance without its APK among those that need somebody, with "Chọn lại APK" first, and lists an
    app once: a chosen file and its copy are the same app.
- Touches:
  - Upstream files changed:
    - `docker/scripts.list`, `scripts/package-release.sh`: `kept_apks.py` beside `instance.py`
    - `docs/internals/scripts-docs-ci.md`: the module
  - New files of the fork:
    - `scripts/kept_apks.py`
- Proof: the first has two processes that create and delete at the same moment, a disk that is full, a copying that is cut
  short, a lost file and an instance from before; the second has the same for Android emulators:

  ```bash
  python3 -B scripts/instance-check.py
  python3 -B scripts/android-emulator-check.py
  swift test --package-path manager
  ```
- On upstream sync: a file that lists `instance.py` for a package needs `kept_apks.py` too. The kept name is the original's,
  as the class cache's key has the file's name in it: when that key changes, look at `kept_apks.add` again.
- Depends on: `instance-command.md`, `instance-android-emulator.md`, `instance-split-apks.md`, `instance-manager.md`
