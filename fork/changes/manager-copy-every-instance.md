# "Sao chép" on the manager's error box has every instance's words

- PR: #168, on thuongtin/apksim
- Why: the box groups instances that failed alike and leaves out the sixth reason on, and copying gave only that, so the
  other instances' commands could not be had.
- Behavior to keep:
  - The box stays short; "Sao chép" copies every instance's name and reason as they are.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Sources/ManagerCore/Question.swift`, `manager/Sources/ApksimManager/Questions.swift`
    - `manager/Tests/ApksimManagerTests/ErrorBoxTests.swift`, `manager/Tests/ManagerCoreTests/QuestionTests.swift`
    - `docs/internals/manager.md`
- Proof: `swift test --package-path manager` (`ErrorBoxTests`)
- On upstream sync: the manager is the fork's; nothing upstream to merge with.
- Depends on: manager-error-boxes-copy.md
