# The manager's notices, undo, and adding several apps at once

- PR: #99, on thuongtin/apksim
- Why: what the manager had done was one line that the next one replaced, a mistake with a category or tag was hard to take
  back, and only one APK could be dropped at a time. The owner chose this from drawings.
- Behavior to keep:
  - Notices stack in the list's lower right corner, move nothing and take no focus. An error stays until it is closed,
    offers the log where there is one, and is never only in a notice. VoiceOver is told of each.
  - Changing the category and adding tags can be undone from the notice and from Edit > Undo, and each instance gets back
    what it had, unless it was changed again since. Deleting offers no undo.
  - Any number of APKs, sets and folders can be dropped or picked at once, and the devices are chosen before anything is
    created. The parts of one app stay one app; two builds of one app stay two, even with
    a part in common, and a copy of a file counts once in an app.
  - Several apps are created one after another, so a broken file leaves the others alone. The card says how far each is
    from apksim's own answers, and its bar counts the apps that are done.
  - Stopping it begins nothing more, deletes nothing and says which apps were not added.
  - Quitting or closing the window while apps are left to add is asked about, with their number. Logging out and shutting
    down are not held up, whatever is open.
  - A sheet, a box, the palette and the context menu act on what was selected when they opened, also when apps being added
    select themselves meanwhile.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Sources/ManagerCore/AddJob.swift`
    - `manager/Sources/ManagerCore/AppFiles.swift`
    - `manager/Sources/ManagerCore/Breakdowns.swift`
    - `manager/Sources/ManagerCore/LabelChange.swift`
    - `manager/Sources/ManagerCore/Notices.swift`
    - `manager/Sources/ApksimManager/Adder.swift`
    - `manager/Sources/ApksimManager/AssignSheet.swift`
    - `manager/Sources/ApksimManager/Leaving.swift`
    - `manager/Sources/ApksimManager/NoticeCenter.swift`
    - `manager/Sources/ApksimManager/NoticeStack.swift`
    - `manager/Tests/ApksimManagerTests/FrozenTests.swift`
    - `manager/Tests/ApksimManagerTests/LeavingTests.swift`
    - `manager/Tests/ApksimManagerTests/Refusing.swift`
    - `manager/Tests/ManagerCoreTests/AddJobTests.swift`
    - `manager/Tests/ManagerCoreTests/AppFilesTests.swift`
    - `manager/Tests/ManagerCoreTests/NoticeTests.swift`
- Proof: `swift test --package-path manager`, and by eye with
  `manager/.build/ApksimManager.app/Contents/MacOS/ApksimManager --demo --count 60 --behind --keys PIPE` and its `over`
  and `drop`
- On upstream sync: nothing of upstream's is touched. Which files make one app must stay as `scripts/apk_info.py` has it.
  Droppable only on the owner's word.
- Depends on: `manager-window.md`, `instance-split-apks.md`
