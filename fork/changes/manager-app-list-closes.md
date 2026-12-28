# The manager's lists of apps and of the form's Category close once a value is chosen

- PR: #152, on thuongtin/apksim
- Why: in "Tạo instance" the list under "App" stayed open after a row was taken, and after files came in by the file
  panel, a drop or a path, and covered the fields below. A click in the field while somebody was typing did not open a
  closed list again, because the field editor takes those clicks.
- Behavior to keep:
  - Taking a row of the App list (click, Return, Tab) closes it, and so does handing over files any other way.
  - Handing over files also drops what was typed in the App field, so that Return does not take it for a path.
  - Typing, the Down arrow or a click in the field opens it again, and more apps can be added.
  - The Category field of "Tạo instance", which takes one value, closes its list the same way.
  - The other token fields (device, tag, maker, search, and Category in the details panel and the assign sheet) keep
    their list open after a row is taken. Their field also opens a closed list on a click while it is being edited.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Sources/ApksimManager/TokenField.swift`
    - `manager/Sources/ApksimManager/ChoiceField.swift`
    - `manager/Sources/ApksimManager/BatchSheet.swift`
    - `manager/Tests/ApksimManagerTests/AppListTests.swift`
- Proof: `swift test --package-path manager` (`AppListTests`)
- On upstream sync: the manager is the fork's; nothing upstream to merge with.
