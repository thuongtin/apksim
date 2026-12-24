# The manager's window: actions in the details, a command palette, a grid that fills its width

- PR: #98, on thuongtin/apksim
- Why: a row of eleven icons without words was hard to read, the grid left a wide gap at its side, and the details were
  empty until something was selected. The owner chose this layout from drawings.
- Behavior to keep:
  - The toolbar over the list has its title and count, the view, "Tạo" and the search with its menu of filters; the button
    that hides the details is over the details. There is no bar of actions and no status bar.
  - Every action has words and stands in the details, for one instance and for many. With the details hidden each is still
    in the menu bar, the context menu and the palette.
    With one instance the details list them all under "Tổng quan"; over the other tabs stand the first two for its state.
  - Selecting moves neither the list nor the grid.
  - With nothing selected the details show what needs attention, what is open and how the Mac is doing. A part that was
    folded stays folded after the app is opened again.
  - Command-K opens the palette: commands, instances, categories and saved filters, found without typing accents. A line
    that does not apply does not run, deleting still asks, and closing it gives the insertion point back, except where a
    command has put it somewhere else (Command-F, Shift-Command-N). For an open instance the first line shows its window.
  - "Đổi category" is Command-L.
  - The grid's cards share out the whole width, at every width.
  - "Nhân bản" and "Đổi proxy" are not shown while apksim has neither.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `manager/Sources/ManagerCore/Palette.swift`
    - `manager/Sources/ManagerCore/CardGrid.swift`
    - `manager/Sources/ApksimManager/AppCommand.swift`
    - `manager/Sources/ApksimManager/AppDrop.swift`
    - `manager/Sources/ApksimManager/BatchAction.swift`
    - `manager/Sources/ApksimManager/DetailTabs.swift`
    - `manager/Sources/ApksimManager/HomePanel.swift`
    - `manager/Sources/ApksimManager/MainToolbar.swift`
    - `manager/Sources/ApksimManager/PaletteView.swift`
    - `manager/Sources/ApksimManager/PanelParts.swift`
    - `manager/Sources/ApksimManager/Questions.swift`
    - `manager/Tests/ApksimManagerTests/BatchActionTests.swift`
    - `manager/Tests/ApksimManagerTests/PaletteFocusTests.swift`
    - `manager/Tests/ManagerCoreTests/PaletteTests.swift`
- Proof: `swift test --package-path manager`, and by eye with
  `manager/.build/ApksimManager.app/Contents/MacOS/ApksimManager --demo --count 60 --behind --keys PIPE` at 1100x640,
  1440x900 and 3200x1500
- On upstream sync: nothing of upstream's is touched. Droppable only on the owner's word.
- Depends on: `instance-manager.md`
