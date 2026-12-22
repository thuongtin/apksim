# The instance manager

`manager/` is a SwiftUI app for macOS that creates, opens, stops, deletes and organises saved instances. Its design,
screens, measurements and limits are in [manager/docs/design.md](../../manager/docs/design.md) (in Vietnamese, as is the
app). It is built from source (`manager/scripts/build-app.sh`); no release ships it.

**It has no other way in than `apksim instance`** ([instances.md](../instances.md)). `Backend.swift` runs `events --stats`
and reads its JSON lines, and runs `create --json`, `inspect`, `set`, `start`, `stop` and `delete` for the rest. So the command line and
the window agree, quitting the manager leaves the instances running, and the `snapshot` line brings them back when it
opens again. What the app keeps for itself is in its preferences: empty categories, saved filters, the layout.
They are under its bundle id, `com.thuongtin.apksim.manager`. It was `dev.apksim.manager`: the first launch under the
new id copies the settings the new one lacks (`EarlierSettings`) and leaves the old ones where they are. It happens in
`Options.defaults`, through which every setting is read, so it comes before the first one is.

**The icon is code**: `build-app.sh` runs `make-icon.swift`, which draws every size of `AppIcon.icns`. Up to 32 pixels it
is another drawing, screens only, on whole pixels. `swift manager/scripts/make-icon.swift OUT.icns FOLDER` also writes
PNGs of 1024, 128, 32 and 16 pixels to look at.

- `ManagerCore` is the logic, without a window: the query and its completions, the plan of a batch, the launch queue
  (4 starting at once, 40 running, 400 MB each with 16 GB left to the Mac), reading the events. `swift test` covers it.
- `ApksimManager` is the window. The table is an `NSTableView` and the grid an `NSCollectionView`, for 1,000 rows.
- **Real devices** come from `apksim devices ... --json` (`DeviceSearch.swift` reads `format` 1, `DeviceBrowser` asks). The
  25,000 devices stay in apksim: the list is one search, 50 at a time, the next page when its end comes into view. A new
  search waits 250 ms for the typing to stop and ends the command of the one before; until its answer is there, Return
  chooses nothing and the select-all button is off. A preset and the catalogue's device that it is are one line when a search finds both: `create` gets
  the preset's name, or `KEY/MODEL` for another model code, chosen in the line's menu or typed whole. Found alone, by a
  model code or level that only the catalogue has, the device is run by its key. A folding one is its preset only, so
  alone it is dimmed. A device that does not run is dimmed, says why, and cannot be chosen; the level of the data is said
  on each line.
- What the catalogue said of the chosen devices is kept in the preferences (`devices`), for the table, the details and
  the names. For an instance made elsewhere `devices show` is asked once (`Store.readDevices`).
- An apksim without `devices`, or with another `format`, gets the list from before the catalogue and a line that says
  so. The catalogue goes to the network only for the button "Tải danh sách mã model" (`devices update`).
- **An instance with a proxy does not open**, here or in `scripts/instance.py`: apksim has no `--proxy`, and it would
  use the Mac's own connection. The day `--proxy` exists, both change together.
- Opening shows the window (`--window nofocus`), of one instance or many. "Mở ẩn" (`BatchAction.startHidden`) opens
  with `--window canvas`, waiting in the menu bar; the queue starts the two kinds with separate commands.
- The switch "Cho Android CLI/adb điều khiển" is `set --adb on|off`, part of an instance's `Labels`, so it is undone like
  one; it is read at the next start, and the details say so while the instance runs otherwise. The serial is in the
  "ADB" column and the details, with "Chép serial adb" in the menus (one a line for several). An apksim that does not
  send `adb` gets no `--adb` and the switch is not shown.
- A command's answer is laid over the rows the events bring: a refusal stays on a closed row until it opens or fails by
  itself (`Refusal`), a row that cannot be decoded is shown as broken, and a line that cannot is said in the window.
- What is typed or pasted is cleaned as `instance.py` wants it before it is sent (`printable`), and what is too long
  blocks the batch form.
- An app's name and icon come from `apksim instance inspect`, asked once for each new path (`Store.readAPKs`); until it
  answers, and when it fails, the name is made from the package. A saved filter written with that older name still finds
  the app (`AppInfo.alias`). An APK, a set of splits (`.xapk`, `.apks`, `.apkm`) or a folder of APKs dropped on the
  middle of the window (the table and what is above it, not the sidebar or the details) opens the batch form with it
  (`AppDrop`).
- Command-Delete and Command-Period in a text field are the field's, not the selection's (`BatchAction.belongsToText`).
- Cloning, snapshots, assigning a proxy: shown off, marked as not supported.

**Checking it.** `--demo` fills it with made-up instances and starts nothing (its preferences are separate).
`--behind` opens it under every other window, `--keys PIPE` takes keys and dropped files (`drop PATH`) from a named pipe (`KeyDriver.swift`) and `--bench`
prints the time of keystrokes and scroll steps, so that none of it takes the focus. `manager/scripts/measure-capacity.py`
measures memory, CPU and first frames of N instances. `.github/workflows/manager.yml` runs the tests and the build when
`manager/`, `scripts/instance.py` or `scripts/apk_info.py` changes; ci.yml starts no Mac runner for it.

Checked by hand on 22 December 2026: five instances of the test app on five devices created as one batch and open
together, each with its own size, ANDROID_ID and data; one stopped with the other four unaffected; the manager quit and
opened again. Not checked: bringing an instance's window to the front, the queue on a Mac short of memory.
