# Pictures and videos can be dropped on an instance

- PR: #143, on thuongtin/apksim
- Why: trying an app that picks or plays media meant copying files into its storage by hand, or `adb push`.
- Behavior to keep:
  - `apksim instance push ID FILE...` puts videos in the instance's `/sdcard/Movies` and pictures in `/sdcard/Pictures`,
    never over a file that is there, under a name MediaStore leaves out (`.apksim-push-*.adbpush`) until the file is whole.
  - The file carries the `user.apksim.pushed` mark, so it is not the importing app's own.
  - `push` runs outside the app's sandbox on storage the app may change: it holds each folder under the state folder by
    descriptor, opened without following a link, and checks that the final name is the file it wrote.
  - An instance apksim runs takes them open or closed once it was opened; an Android emulator only while it is on.
  - In the manager, media dropped on an instance's screen or icon, or chosen in its details, goes to that instance; an
    app dropped there is added. Dropped together with an app, pictures and videos are not copied, and are not called
    "not apps": they are to be dropped by themselves.
  - One click acts in a manager window that is not active: the desk's screens and icons are buttons, Command-click
    selects, and the later click of a double-click is dropped only after the first one did something. A card that shows
    only in part gets the click too: nothing scrolls while the button of the mouse is down.
    The app that a click on the shelf opened stays the one selected.
- Touches:
  - Upstream files changed: `scripts/instance.py`, `scripts/instance-check.py`, `scripts/android-emulator-check.py`,
    `scripts/package-release.sh`, `docker/scripts.list`, `docs/instances.md`, `manager/Sources/ApksimManager/AppDrop.swift`,
    `manager/Sources/ApksimManager/Backend.swift`, `manager/Sources/ApksimManager/DemoBackend.swift`,
    `manager/Sources/ApksimManager/DetailView.swift`, `manager/Sources/ApksimManager/Store.swift`,
    `manager/Sources/ApksimManager/BatchSheet.swift`,
    `manager/Sources/ApksimManager/LibrarySheet.swift`, `manager/Sources/ManagerCore/AppFiles.swift`,
    `manager/Tests/ManagerCoreTests/AppFilesTests.swift`, `manager/Sources/ManagerCore/CoreWords.swift`,
    `manager/Tests/ManagerCoreTests/CoreWordsTests.swift`,
    `manager/Tests/ApksimManagerTests/Refusing.swift`
  - New files of the fork: `scripts/media_push.py`, `manager/Sources/ManagerCore/Push.swift`,
    `manager/Tests/ManagerCoreTests/PushTests.swift`
- Proof: `scripts/instance-check.py` and `scripts/android-emulator-check.py` ("push:" checks); `swift test` in `manager/`
  (`PushTests`). The swaps of folder and file between two steps of `push`: `scripts/instance-check.py`.
- On upstream sync: if upstream adds its own way to copy files into an instance, keep one command and the drop on an
  instance's screen.
