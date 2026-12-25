# The manager's measures: one set of sizes, and a table that shows its columns whole

- PR: #109, on thuongtin/apksim
- Why: the owner saw parts of unequal size that stood off each other's edges. Every view had numbers of its own, scroll
  bars pushed what was beside them, and the table cut off "Proxy" while "Tên" and "Trạng thái" had room to spare.
- Behavior to keep:
  - Sizes and gaps come from `Space`, `Size` and the fonts in `Style.swift`. Fields, buttons, menus and tabs are 28
    points high, on every screen; a field for several tags grows by lines.
  - A symbol at the start of a row stands in the same square on every row, and one at the end too, so their centers are
    on one line. A column's title starts where its texts do.
  - Scroll bars that are always shown move no edge and cover nothing at the end of a row.
  - The table's columns share its width out: as many as can be are whole, from the first, also after one was dragged to
    another place. A width the user gave a column stays, also one from before this change, as far as the others leave
    room for it.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Sources/ManagerCore/ColumnFit.swift`
    - `manager/Tests/ApksimManagerTests/MeasuresTests.swift`
    - `manager/Tests/ManagerCoreTests/ColumnFitTests.swift`
- Proof: `swift test --package-path manager --filter 'ColumnFitTests|MeasuresTests|TokenFieldTests'`, and by eye with
  `--demo --count 60 --behind --keys PIPE`, once more with `-AppleShowScrollBars Always`, at 1100x700, 1440x900 and
  3000x1650
- On upstream sync: nothing of upstream's is touched. Droppable only on the owner's word.
- Depends on: `instance-manager.md`, `manager-window.md`
