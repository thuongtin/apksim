# The manager's list of apps closes once an APK is chosen

- PR: #152, on thuongtin/apksim
- Why: in "Tạo instance" the list under "App" stayed open after a row was taken, and after files came in by the file
  panel, a drop or a path, and covered the fields below. A click in the field while somebody was typing did not open a
  closed list again, because the field editor takes those clicks.
- Behavior to keep:
  - Taking a row of the App list (click, Return, Tab) closes it, and so does handing over files any other way.
  - Typing, the Down arrow or a click in the field opens it again, and more apps can be added.
  - Other token fields (device, category, tag, maker, search) keep their list open after a row is taken. Their field
    also opens a closed list on a click while it is being edited.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Sources/ApksimManager/TokenField.swift`
    - `manager/Sources/ApksimManager/ChoiceField.swift`
    - `manager/Sources/ApksimManager/BatchSheet.swift`
    - `manager/Tests/ApksimManagerTests/AppListTests.swift`
- Proof: `swift test --package-path manager` (`AppListTests`)
- On upstream sync: the manager is the fork's; nothing upstream to merge with.
