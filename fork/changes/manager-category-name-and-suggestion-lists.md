# The name of no category is refused everywhere in the manager; suggestion lists keep their rows in sight

- PR: #127, on thuongtin/apksim
- Why: the sidebar renamed a category to "Chưa xếp", the choice of none; a list of suggestions opened again after Escape
  could have the row Return takes out of sight; the Category list in the details panel was cut off at its bottom.
- Behavior to keep:
  - No category is renamed or added as "Chưa xếp", with or without accents or capitals; the failure says why.
  - A list of suggestions opens with its highlighted row in sight.
  - In the details panel at the window's smallest size (1100x640) every suggestion of Category and Tag can be seen and
    chosen, and opening a list moves nothing else.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Sources/ApksimManager/TokenField.swift`
    - `manager/Sources/ApksimManager/Store.swift`
- Proof: `swift test --package-path manager`
- On upstream sync: the manager is the fork's; nothing upstream to merge with.
- Depends on: `manager-three-small-fixes.md`
