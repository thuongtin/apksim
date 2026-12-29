# delete names the files it may not remove, and finishes once they are unlocked

- PR: #165, on thuongtin/apksim
- Why: a file locked (`uchg`) or kept by an access control list stopped `delete` partway with `[Errno 1]`.
- Behavior to keep:
  - What can be removed is; each thing that cannot is named in words, with how to go on, and no `[Errno]`.
  - The same `delete` finishes after the lock is off, and `list` works meanwhile.
  - No flag or access control list is taken off, and no link is followed.
  - A locked `.lock` file is not reported as data in use.
  - The manager app, which shows no such instance any more, gives the whole command to run in Terminal: with the path of
    the apksim it uses, quoted where the shell needs it, since not every install puts one on the PATH.
- Touches:
  - Upstream files changed: `docs/instances.md`
  - `scripts/instance.py`, `instance-check.py`, `manager/Sources/ManagerCore/CoreWords.swift`,
    `manager/Tests/ManagerCoreTests/CoreWordsTests.swift`, `docs/internals/manager.md`,
    `manager/Sources/ManagerCore/Launcher.swift` (`runnable`), `manager/Sources/ApksimManager/Backend.swift`
  - New files of the fork: `manager/Tests/ApksimManagerTests/DeleteCommandTests.swift`
- Proof: `scripts/instance-check.py` (`locked_files`, on a Mac), `CoreWordsTests`, `DeleteCommandTests`.
- On upstream sync: as instance-delete-races.md.
- Depends on: instance-delete-races.md, instance-delete-refusals.md
