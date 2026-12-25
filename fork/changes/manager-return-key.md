# Return in the manager's fields with chips keeps what is chosen

- PR: #102, on thuongtin/apksim
- Why: the first suggestion counted as highlighted whenever the field had the focus, so Return pressed once more after choosing
  put the first category, or the first brand, in the place of the chosen one.
- Behavior to keep:
  - With something chosen, nothing typed and no row reached with the arrows, Return takes no row. That holds in every field
    with chips: the forms, the details, the brand of the device list.
  - That Return applies "Đổi category" and "Thêm tag" when there is something to apply. Command-Return does as before.
  - What is chosen already, typed again in full, leaves the field on Return, and the next one is the form's.
  - With nothing chosen Return still takes the first row, and typing or an arrow still chooses another.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Tests/ApksimManagerTests/ReturnKeyTests.swift`
- Proof: `swift test --package-path manager`
- On upstream sync: nothing of upstream's is touched. Droppable only on the owner's word.
- Depends on: `manager-window.md`, `manager-notices.md`
