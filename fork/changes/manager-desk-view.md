# The manager opens on a desk of the apps' screens

- PR: #139, on thuongtin/apksim
- Why: the table with a sidebar is for looking after many instances; opening and watching a few apps needed a simpler
  first view.
- Behavior to keep:
  - The manager's window opens on the desk unless it was left in the management view (`mode` in its settings): a screen
    for each instance that is not stopped, a shelf of the stopped ones that one click opens.
  - Cmd+0 is the desk, Cmd+1 and Cmd+2 the table and grid; every earlier action stays reachable.
  - A failed screen can be dismissed to the shelf, and returns when the instance fails again; a second click of a double
    click opens nothing; a landscape `WxH` device is drawn landscape.
  - "001" is left out of a shown name only when the app has one instance; saved names are not changed.
- Touches:
  - Upstream files changed: `manager/Sources/ApksimManager/MainView.swift`, `manager/Sources/ApksimManager/Interface.swift`,
    `manager/Sources/ApksimManager/AppCommand.swift`, `manager/Sources/ApksimManager/ApksimManagerApp.swift`,
    `manager/Sources/ApksimManager/Store.swift`, `manager/Sources/ApksimManager/InstanceTable.swift`,
    `manager/Sources/ApksimManager/InstanceGrid.swift`, `manager/Sources/ApksimManager/PaletteView.swift`
  - New files of the fork: `manager/Sources/ManagerCore/Desk.swift`, `manager/Sources/ApksimManager/DeskView.swift`,
    `manager/Sources/ApksimManager/AppIconView.swift`, `manager/Tests/ManagerCoreTests/DeskTests.swift`
- Proof: `swift test` in `manager/` (`DeskTests`); screenshots of the demo at 1100x800, 1600x960 and a very wide window.
- On upstream sync: if upstream reworks the manager's window, keep the desk as the default view over whatever the list
  becomes.
