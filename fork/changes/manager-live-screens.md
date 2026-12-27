# The desk shows a picture of each running app

- PR: (number added when opened), on thuongtin/apksim
- Why: the desk stood an icon where each app's screen is; which app is doing what could only be seen in its window.
- Behavior to keep:
  - `thumb MAXPX [HASH]` answers the latest frame made small, in one line, and `same` when unchanged. It is read-only
    under a write lease, and not logged.
  - The manager asks about once a second, only while its window can be seen and that screen is scrolled into view. The
    picture lives in memory only, is for looking, and a click on it shows the real window.
  - Without a picture (not answered yet, an Android emulator, an older apksim) the app's icon stands there.
- Touches:
  - Upstream files changed: `runtime/src/main/java/dev/apksim/Host.java`, `runtime/src/main/java/dev/apksim/WriteLease.java`,
    `scripts/run-quick-checks.py`, `docs/internals/control-commands.md`, `docs/internals/manager.md`,
    `docs/internals/scripts-docs-ci.md`, `manager/Sources/ApksimManager/DeskView.swift`, `manager/docs/design.md`
  - New files of the fork: `runtime/src/main/java/dev/apksim/Thumbnail.java`, `scripts/ThumbnailCheck.java`,
    `scripts/check-thumbnail.sh`, `manager/Sources/ManagerCore/Thumb.swift`, `manager/Sources/ApksimManager/LiveScreen.swift`,
    `manager/Tests/ManagerCoreTests/ThumbTests.swift`
- Proof: `scripts/check-thumbnail.sh`; `swift test` in `manager/` (`ThumbTests`).
- On upstream sync: if upstream adds its own small picture of a screen, keep one command and the desk's asking only for
  what can be seen.
