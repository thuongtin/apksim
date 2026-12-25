# Four small faults of the manager

- PR: #104, on thuongtin/apksim
- Why: found by the reviews of the pull requests before, and each seen again before it was fixed.
- Behavior to keep:
  - The form keeps an app that was dropped on it while an instance is being made of the same file by an earlier drop, by the
    name it had. It keeps the build that was chosen too: when the instance made of the file is gone, or a newer instance has
    another build, the file is chosen by its path again. For an app from the list a line on the form says that its APK is
    another by now.
  - A link to an APK that is there too, or to a copy of one, counts once in an app, as a copy does.
  - The card of the apps being added says "Đã dừng" of an instance that had opened and was closed since, and counts it among
    those that opened. "Đã tạo, chưa mở" is for one whose app was never seen open, though apksim was asked to open it.
  - An Android emulator that runs without its app is in "Cần xử lý", in the sidebar and in the details, and a notice says so once.
    When it then ends by itself, a notice says that it stopped.
  - No chip of a form's field is wider than the field: a long path is cut in the middle.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Tests/ApksimManagerTests/ListedAppTests.swift`
- Proof: `swift test --package-path manager`
- On upstream sync: nothing of upstream's is touched. Droppable only on the owner's word.
- Depends on: `manager-notices.md`, `instance-kept-apks.md`
