# Names that differ only by case, each instance's own file name, and the mark of an emulator without its app

- PR: #107
- Why: "Hồi quy" and "hồi quy" became two categories; an instance showed the file name of another one with the same APK;
  an Android emulator that was open without its app had a green dot while it was listed among those that need somebody.
- Behavior to keep:
  - A category or a tag that differs from one that is there only by case, the spaces around it or how Unicode writes its
    accents is that one, wherever it is typed: the fields, the sidebar, renaming, and the batch form. "Tạo" is not offered for it.
  - Accents count: "Ma" and "Mã" are two names. The rule is `String.name(in:)`, not `String.folded`.
  - Renaming a category to another case of its own name works. Renaming it to another one's name is refused.
  - Two names that were saved apart before stay apart.
  - `instance.json` has `app.file`, what the instance's own file was called. `create` and `set --apk` write it, and `list --json`
    has it, `null` for an instance without it, which is read as before. The path of the shared copy does not change.
  - Giving an instance from before its copy does not make up a name: the file's own is used.
  - An apksim from before `app.file` lists an instance that has it as `broken`, as with `kind`.
  - An emulator that runs without its app has the failed mark, an icon and words, in the table, the grid and the details, and
    is under that state in the filter. It is still running: it can be stopped, and is under "Đang mở".
  - A test takes away the preferences it made, and no others.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Sources/ManagerCore/Rows.swift`: `String.name(in:)`, `app.file`
    - `manager/Sources/ManagerCore/Model.swift`: `mark`
    - `scripts/instance.py`: `file_name`
- Proof: the first has two files with the same content under two names, `set --apk`, an older `instance.json` and one with a
  path for a name; the last has the names, the marks and that such an emulator stops:

  ```bash
  python3 -B scripts/instance-check.py
  python3 -B scripts/android-emulator-check.py
  swift test --package-path manager
  ```
- On upstream sync: nothing of upstream's is touched. The files are the fork's own, and in the entries below too.
- Depends on: `instance-kept-apks.md`, `instance-android-emulator.md`, `instance-manager.md`
