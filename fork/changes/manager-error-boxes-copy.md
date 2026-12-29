# The words of the manager's error boxes can be copied

- PR: #167, on thuongtin/apksim
- Why: after a delete that left locked files, the box told the user to run a command in Terminal, but its text could not
  be copied, and the instance was gone from the list, so the box could not be opened again.
- Behavior to keep:
  - Every box that says what went wrong has "Sao chép" (also Shift-Command-C), which copies the title and the whole text.
  - Copying does not dismiss what was said: the box comes back.
  - A very long text is shown without its middle, keeps its end, and is copied whole.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Sources/ApksimManager/Questions.swift`
    - `manager/Sources/ApksimManager/Interface.swift`
    - `manager/Sources/ApksimManager/Store.swift`
    - `manager/Tests/ApksimManagerTests/ErrorBoxTests.swift`
- Proof: `swift test --package-path manager` (`ErrorBoxTests`)
- On upstream sync: the manager is the fork's; nothing upstream to merge with.
