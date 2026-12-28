# delete removes nothing it cannot finish, and no live instance's data

- PR: #000 on thuongtin/apksim
- Why: `delete` in a folder that cannot be written stopped with a bare `[Errno 13]`, some of it already gone; a delete
  left as `.deleted-<id>` was finished, data included, although `<id>` had an instance again.
- Behavior to keep:
  - Where a folder cannot be written, nothing is deleted and the message names it (in Vietnamese in the manager).
  - A leftover is not finished while its id has an instance.
- Touches:
  - Upstream files changed: `docs/instances.md`
  - `scripts/instance.py`, `instance-check.py`, `manager/Sources/ManagerCore/CoreWords.swift`,
    `manager/Tests/ManagerCoreTests/CoreWordsTests.swift`
- Proof: `scripts/instance-check.py`, `CoreWordsTests`.
- On upstream sync: as instance-delete-races.md.
- Depends on: instance-delete-races.md.
