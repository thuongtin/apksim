# Four small faults of the manager

- PR: #104, on thuongtin/apksim
- Why: found by the reviews of the pull requests before, and each seen again before it was fixed.
- Behavior to keep:
  - The form keeps an app that was dropped on it while an instance is being made of the same file by an earlier drop, by the
    name it had.
  - A link to an APK that is there too counts once in an app, as a copy does.
  - The card of the apps being added says "Đã dừng" of an instance that had opened and was closed since, and counts it among
    those that opened. "Đã tạo, chưa mở" is only for one that never opened.
  - An Android emulator that runs without its app is in "Cần xử lý", in the sidebar and in the details.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Tests/ApksimManagerTests/ListedAppTests.swift`
- Proof: `swift test --package-path manager`
- On upstream sync: nothing of upstream's is touched. Droppable only on the owner's word.
- Depends on: `manager-notices.md`, `instance-kept-apks.md`
