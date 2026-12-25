# The APKs that instances used are a library

- PR: #112, on thuongtin/apksim
- Why: the copy of an APK went with the last instance that used it, so making the next one meant finding the download again.
  The owner asked for a library to choose from.
- Behavior to keep:
  - A copy of an APK stays when the last instance that uses it is deleted or gets another APK. Only
    `apksim instance delete-apk APK --yes` deletes one, and it refuses while an instance uses it (`in-use`) or while an
    `instance.json` that cannot be read may name it (`unknown-use`).
  - The library is the copies in `instances/.apks` (`instance-kept-apks.md`): no second copy and no list beside it. The APKs of
    the instances there are now are in it without anybody doing anything.
  - `apks`, `add-apk` and `delete-apk` hold to the rules of the other commands: `--json` answers, a code for each
    refusal that a program may act on, and work on several at once.
  - `add-apk` and `delete-apk` take the lock that `create` and `set --apk` take, so none falls between another's two steps.
    What fails leaves no copy that was not there before.
  - What is the same byte for byte is there once. Two versions of an app are two.
  - Listing opens no APK that was read before: `.apks/.info` has its package, version, name and icon. It is a cache that
    anybody may delete.
  - What an APK says of itself cannot spoil the list: no control characters in its name and version, and no version code
    that the manager cannot read (beyond 64 bits it is left out).
  - The manager's forms and its palette offer the library, the last used first, and "Kho APK" shows all of it, with which
    instances use each. Choosing a file and dropping one work as before. A form does not wait for the library.
  - An apksim that lacks `apks` leaves the manager as it was before.
- Touches:
  - Upstream files changed:
    - `docs/internals/scripts-docs-ci.md`: what `kept_apks.py` and `apk_info.py` do
  - New files of the fork:
    - `manager/Sources/ApksimManager/LibrarySheet.swift`
    - `manager/Sources/ManagerCore/KeptAPK.swift`
    - `manager/Tests/ApksimManagerTests/LibraryTests.swift`
    - `manager/Tests/ApksimManagerTests/ShortcutTests.swift`
    - `manager/Tests/ManagerCoreTests/KeptAPKTests.swift`
- Proof: the first has a delete that races a create, a copy in use, an `instance.json` that cannot be read, a broken APK, the
  same content twice and two versions of an app:

  ```bash
  python3 -B scripts/instance-check.py
  swift test --package-path manager --filter 'KeptAPKTests|LibraryTests|ShortcutTests'
  ```
- On upstream sync: an apksim from before this deletes the copies that no instance uses at its `create`, `set --apk` and `delete`.
  If upstream gets saved instances of its own, whatever deletes copies there must ask first.
- Depends on: `instance-kept-apks.md`, `instance-command.md`, `instance-split-apks.md`, `manager-window.md`, `manager-measures.md`
