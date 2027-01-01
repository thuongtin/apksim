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
  (4 starting at once, 40 running, 400 MB each, 4.5 GB for an Android emulator, with 16 GB left to the Mac), reading the events. `swift test` covers it.
- `ApksimManager` is the window. The table is an `NSTableView` and the grid an `NSCollectionView`, for 1,000 rows.
- **The window has two views** (`Interface.mode`, saved as `mode`). The desk (`DeskView`, the default) stands a screen
  for each instance that is not stopped beside the next, shaped as its device, over a shelf of the stopped ones that one
  click opens. What it is laid out from, the arrow keys' moves, and the names shown without their " 001" (only the one
  instance of an app, only the name the form gave) are `ManagerCore/Desk.swift`. The other view is the sidebar with the
  table or grid, unchanged; anything that picks one of the sidebar's lists goes there (`Interface.show`). The desk clears
  the filters first, as a filtered-out instance drops out of the selection.
  - **A running app's picture** (`LiveScreen`) is asked for once a second with `thumb MAXPX [HASH]` on its control port
    (`ManagerCore/Thumb.swift`, `Thumbnail.java`), only while the window's occlusion state says it can be seen and the
    screen is scrolled into view. One line answers it: the latest frame divided by a whole factor to 900 pixels a side or
    less (a phone at 2x), BGRA in base64, or `same` when it still has the hash that was sent. Nothing is compressed or
    written to disk, and the command is not logged (the log would grow a line a second). Until the first answer, and for
    an Android emulator or an instance started by an apksim without the command, the icon stands there, and again after a
    `none`: the last picture is taken down. `none` is a window with `FLAG_SECURE`, as a device's overview blanks it, and an
    app behind the home or lock screen or a browser page, whose renderer still holds what its windows showed, secure ones
    too. `shot` and the window are as before.
  - Measured on a Mac at load 17 to 48, the test `Animator` app and a still list, pictures of 411x891 (an answer of
    1.95 MB), four interleaved 20 s windows: the app's process used 1.4% of a core more while animating (7.7% to 9.1%)
    and 0.6% more while still; it drew 120 fps with and without, and a round trip took 13 ms (median). The manager with
    both running used 1.2% of a core against 0.4% covered, about 0.4% per app. Reading the answer as a `String` had cost
    it 2.8% per app, so the line stays bytes. Not measured: many apps in view at once, tablet-sized screens, a Mac
    on battery.
  - A covered window asks nothing (the probe's `--behind` window reports not visible), and a screen scrolled out of
    view stops being asked: checked with four running apps at 1100x800, where two were in view.
  - Not `surfacewatch` (docs/shared-surfaces.md), which sends every presented frame at full size, copies each one, and
    takes one watcher: the desk wants one small picture a second from many instances.
  - A screen's shape comes from `Desk.size(of:)`, which reads `WxH`, `WxH@d` and `WxHpx@Ndpi` as `Device.java` does; a
    named device is drawn upright until `devices show` has answered.
  - "Bỏ qua" on a failed screen puts its instance on the shelf (`Desk.Dismissals`, saved as `dismissedFailures`). The
    mark is the last opening, exit code and title, so a new failure shows again. The "Cần xử lý" list still has it.
  - A card's screen and a shelf icon are `Button`s, not tap gestures: a tap gesture ignores the first click in a window
    that is not active. A repeat of a click that did something does nothing (`Desk.repeats`): the first click moves the
    cards, so the second would open whatever slid under the pointer. Command-click adds to the selection; the focus it
    moves does not replace it. Checked with posted mouse events in a window that was not active, not with a real mouse.
  - An icon that leaves the shelf with the focus on it hands the focus to its neighbour, which would move the selection
    to an app nobody chose. A focus that moves with no press of the mouse or of a key goes back to the one selected.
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
  use the Mac's own connection. The day `--proxy` exists, both change together. `APKSIM_BROWSER_PROXY` in the manager's own environment goes to every
  `instance start`, which uses or refuses it (browser.md "Proxy"). When one used it (`Outcome.browserProxy`), a floating
  notice says that the app's own connections do not, once for each time somebody opens instances (`Store.saidProxy`).
- Opening shows the window (`--window nofocus`), of one instance or many. "Mở ẩn" (`BatchAction.startHidden`) opens
  with `--window canvas`, waiting in the menu bar; the queue starts the two kinds with separate commands.
- The switch "Cho Android CLI/adb điều khiển" is `set --adb on|off`, part of an instance's `Labels`, so it is undone like
  one; it is read at the next start, and the details say so while the instance runs otherwise. The serial is in the
  "ADB" column and the details, with "Chép serial adb" in the menus (one a line for several). An apksim that does not
  send `adb` gets no `--adb` and the switch is not shown.
- A command's answer is laid over the rows the events bring: a refusal stays on a closed row until it opens or fails by
  itself (`Refusal`), a row that cannot be decoded is shown as broken, and a line that cannot is said in the window.
- **The boxes about deleting, replacing a backup, restoring and ending by force say which instance they mean.** Names
  need not be unique, so one that another instance also has gets the end of its id, as much of it as tells them apart
  ("Quay (id ...78f1)"); the details show the whole id as "Slot dữ liệu". The box about deleting several names them, five
  and then a number. Before, three instances called "Quay" had the same box, "Xóa Quay?".
- **An instance that changes while its box is open is left alone, and the window says which and why** (`Question.confirm`).
  All four boxes hold the instances as they were when asked. One that was opened, is being copied, or has another backup
  than the box spoke of is not deleted, backed up over or restored: its backup would go without anybody having been asked.
  The others are done, and the box of `Failure` names it with the reason. One that stopped by itself before "Buộc dừng"
  was pressed is only a line over the list, as nothing went wrong. Before, deleting did not look at the backup, and
  "Đã xóa 2 instance" was all that was said of three.
- **What apksim refuses** to delete, back up, restore or save is told in a box that stays until it is closed (`Failure`,
  `Store.failures`): which instances, how many of how many, and each reason once with the names it is about. An error with
  each one's own path in it, a full disk say, is one reason: it is shown as the first one's, and says so. It was a
  notice that is gone after 5 seconds, with the first reason only. What did work is said that way (`NoticeStack`).
  One box is open at a time; the next comes half a second after (`Questions`). Edits refused together are told together. An
  instance that the answer says nothing of counts as refused, so it is not taken off the list as deleted.
- **A box that says what went wrong can be copied** (`Questions.copyButton`, both that box and the one about forcing a
  stop): "Sao chép" (Shift-Command-C) puts the title and the whole text on the clipboard: for several instances, where the box
  groups alike reasons and shows a few, every instance's own name and words (`Question.whole`). Any button closes a SwiftUI
  alert, so the box comes back half a second later: the failure is queued first again (`Store.tellAgain`), and the
  question about forcing is asked again as nothing answered it. An alert does not scroll, and in a test one with 60 long
  paths was 3500 points tall, so a text of more than 32 wrapped lines is shown without its middle (`Questions.shown`);
  the end, where apksim says what to do, stays, and the copy has all of it. `ErrorBoxTests` use a pasteboard of their own
  (`Interface.pasteboard`). Not checked: VoiceOver reading the boxes aloud, and Tab to the button with full keyboard access.
- **The sentences of `instance.py` come in English and are shown in Vietnamese** (`CoreWords`). They have no code, and the
  apksim in use can be another version, so they are known by their words: a table of patterns, whose parts that are
  themselves sentences (`cannot save: [Errno 28] ...`) are looked up again. One that it does not know is shown as it
  came, without the id in front, so that no error is hidden. `CoreWordsTests` reads the sentences out of `instance.py`,
  `android_emulator.py` and `apk_info.py` and fails for one that the table lacks: a new `Refused("...")` there needs its
  line here. Left as they are: an app's own exit reason and what a control port answers, which are for the log's reader.
- What is typed or pasted is cleaned as `instance.py` wants it before it is sent (`printable`), and what is too long
  blocks the batch form.
- An app's name and icon come from `apksim instance inspect`, asked once for each new path (`Store.readAPKs`); until it
  answers, and when it fails, the name is made from the package. A saved filter written with that older name still finds
  the app (`AppInfo.alias`). APKs, sets of splits (`.xapk`, `.apks`, `.apkm`) and folders of APKs dropped on the
  list's column, or on the form, go into the batch form (`AppDrop`); the zone says how many before they are let go.
- **Which files are one app** is decided by `AppFiles.targets`. A set or a folder is one app. Loose APKs with the same
  package are its parts and go to apksim as one folder of links in
  `~/Library/Application Support/com.thuongtin.apksim.manager/sets`, the same one each time and never deleted, because an app
  that was chosen and has no instance is there only, and the instances of an apksim that keeps no copies use it. It is never the folder they lie in: an APK downloaded there later would break the
  app. `inspect` has the last word: when it refuses the folder, and finds a whole app in each APK by itself, or in those
  of each folder they come from, they are builds of one app and stay apart. A copy of a file that is there too
  (`app (1).apk`, the same byte for byte, or a link to it) counts once in an app, as a set with a part twice is refused. A single APK is read without
  saying that it is a part, so a part dropped alone is refused by apksim and not here.
- **Pictures and videos** dropped on one instance's screen or icon (`MediaDrop`), or chosen in its details, go to
  `apksim instance push` (`scripts/media_push.py`); apps dropped there are still added. Where the drop was is where the
  answer is shown (`Store.pushes`, `PushState`), for 8 s, so the layout does not move; why a file was refused is a notice.
- **An instance runs from apksim's copy of its APK** ([instances.md "The APK"](../instances.md#the-apk)), so its row does not
  say where the file that was chosen lies, only what it was called: `app.file` (`Instance.apkFile`), which the details show. The
  copy's own name is that of the first file with its content, maybe another instance's. `Store.copies` remembers the place, for the files somebody chose, or the form would list the app twice.
  A file that is chosen again is compared with its copy byte for byte: a newer build under the old name is another choice.
- **The library of APKs** ([instances.md "The library"](../instances.md#the-library)) is what `apksim instance apks --json`
  answers (`KeptAPK`, `Store.library`); the manager keeps no list of its own. It is read at the start and after what
  changes it, one reading at a time: what asks while one runs gets one more after it. The rows say what each APK is
  from apksim's cache, so a form opens with the list that is there already and never waits for an APK to be read. With an apksim
  that lacks the command there is no library, and the rest is as before.
  - `LibrarySheet` ("Kho APK", Shift-Command-K, and the row at the sidebar's foot): search, add, create from the chosen, delete. It says which
    instances use each, and does not offer to delete one of those; apksim refuses it too (`in-use`). While it adds or
    deletes it takes no other files: the button is off, and what is dropped springs back. It and the create form do not
    open over each other (`Interface.openForm`, `openLibrary`), or the second would come up when the first is closed.
  - The create forms offer the library under the field for the app (`KeptAPK.choices`, `Store.picks`): one line for each build,
    the last used first, then the apps that are not in it. The newest build of an app that has instances is that app of
    the list, with its id, so it is not there twice. Any other is chosen by its path, as a file is, so the form has one way
    for both.
  - The palette finds them by name and version, not by package: `com` would find them all.
  - The times are compared exactly and shown in days: several APKs added at once have the same second.
- **Instances from before there were copies** (`kept` is `false`) get theirs in the background, each once in a run of the
  manager (`Store.keepAPKs`, `set ID --apk` with its own path), because the file may be deleted before the next start. The
  one whose file is gone, or is another app, is `failed` with that reason and offers "Chọn lại APK" first, as its notice
  does (`Fault.needsAPK`). Another reason (no room) is not told: it opens from its file as before. Only one that
  apksim refused as `open` is tried again, once it has closed: a copying that failed is not, whatever its row said meanwhile, and
  the others still get theirs. One that a backup or a restore waits for is left until that is done (`Store.copying`).
- **The form follows the files it has** (`Store.listed`): a file stops being listed once an instance is made of it, as the app is
  there with its package then. The form had the file's path, so it lost an app that was dropped again while an earlier drop of
  it was still being added. Listing the file as well while the form is open was tried: two apps of one name then have their
  ids behind it. The form remembers the APK that each app was chosen with (`BatchSpec.apks`), as the app's id says only
  "its newest APK". So it goes back to the file when the instance made of it is gone, and when a newer instance has
  another build: the file is then listed by its path again, beside the app. An app from the list has no file to go back to.
  When its APK becomes another, the form keeps the app and a line under the list says so (`BatchSpec.replaced`). Not done:
  when the last instance of an app from the list goes while the form is open, its chip stays with the package's name and
  makes nothing.
- **What changes an APK goes first**: apksim refuses to open, delete, back up or restore an instance that is busy, so these wait
  for `Store.apkWork`. "Đổi file APK" is for one closed instance, and is not offered with an apksim whose rows have no `kept`.
- **Several apps are several `create` commands**, one after another (`Adder`, `AddJob`), as `create` refuses all it is
  given when one is refused. So a broken file leaves the others alone. The form closes at once and the card in the corner
  says how far each app is, from `create`'s answers and the instances' `RunState` and `Stage`; the bar is the number of
  apps that are done, and there is no percentage. Stopping it (also "Dừng thêm app" in the menu bar and the palette)
  begins nothing more, takes those that wait to open out of the queue and deletes nothing: each line says "Đã tạo" or
  "Chưa thêm". The one being created is finished, as the command is at it. One app alone is created while the form
  waits, as before. A file already known to be broken blocks the form only when no other app is in it (`BatchPlan`), and
  is read again each time the form opens.
- **Quitting while apps are left to add is asked about** (`Leaving`), since what has not begun is lost: Command-Q, the
  Dock, and the window's close button, whose action it takes over, as closing the window quits the app. The box counts down
  while the adding goes on behind it, and goes when nothing is left. Logging out and shutting down (a quit event with a
  reason) are never asked back and quit whatever is open, which AppKit refuses while there is a sheet. With the form open,
  Command-Q and the close button do nothing, as AppKit has it: nothing is lost then either.
- **What is asked about is settled when it is asked** (`Interface.Assign`, `Question`, the context menu's and the palette's
  own `ids`): apps that were being added select themselves when they are done, and "Áp dụng" once gave them the
  category meant for others. An instance that is gone by then is left out. The menu bar acts on the selection at the click.
- **Notices** (`Notices`, `NoticeCenter`, `NoticeStack`) stack in the list's lower right corner, errors on top. Only news
  makes room when there are more than four, and the same error again takes the place of the first. They move
  nothing and take no focus. News goes after 5 seconds, or 10 when it can be undone, and waits while the pointer is on
  it; an error stays until it is closed, and is never only there: the list, the details or a box says it too. VoiceOver
  is told of each. A notice that goes, however it does, lets the others go again (`isHeld`): no "left" comes from the pointer
  for one that is not there. With Reduce Motion they come and go without moving. Instances that break are told once, together
  (`Breakdowns`), with "Xem log" for one: an Android emulator that is on without its app too, whose state is "running". When
  that one then ends by itself, it is told again, as stopped.
- **Undo** of a category or a tag is in its notice and in Edit > Undo, and gives each instance what it had (`LabelChange`),
  field by field and only where the field still has what was written, so what was edited since stays. The notice says how
  many went back, how many were left because of a newer change, and how many are deleted. When the same field of the same instance is changed again, the older
  notice goes. Undoing in the notice takes that step out of Edit > Undo. Deleting offers none, as it is for good.
- Command-Delete and Command-Period in a text field are the field's, not the selection's (`BatchAction.belongsToText`).
- Cloning and assigning a proxy are not shown, as apksim has neither; the batch form says that a proxy is not supported.
- A backup is for every closed instance of either kind (`Instance.canBackUp`), except one with a proxy, which apksim does
  not open. One that was never opened has no data, which `instance.py` says. The words say "máy ảo" only of an Android
  emulator (`Instance.noun`, `backupNote`, `Question.restoreLoses`).
- While an apksim instance's data is copied, `keep` holds the slot's lock, which `view` would read as the app running.
  `keep` writes `backup` or `restore` into `copy.lock`; `view` answers `stopped` with that `stage` and no `pid` while the
  lock is held (`moving`), and `stop` refuses. `Rows.swift` reads `stage` for both kinds. A killed copy lets the lock go,
  so nothing has to be cleared. `push` holds `push.lock` shared while it writes and `keep` takes it whole right after
  `copy.lock`, so no file goes in between a look and a write; `push` also refuses while `restore.old` is left, as the next
  launch would take the files back out. `Store.take` measures the data again when such a stage ends, and `Store.copy`
  after its own, as one can be over between two readings of `events` (one from the command line that fast is missed).
- **A delete takes all of an instance or none.** With `run.lock`, `push.lock`, the slot and the folder's lock held it writes
  `delete` into `copy.lock`, so `closed_lock` answers `no instance`; first the folder is renamed to `.deleted-ID`, then
  the data slot and the browser's folder are removed, then the folder. Cut short before the rename the instance is whole;
  after it no command opens it, and the next `delete` (of this id or any other) removes what is left, found by the id
  (`data_left`), under the slot's and the browser's locks. Before anything is made or removed, `writable` refuses a
  folder that is read-only or locked (the instance's own, and each one something has to leave), and a leftover whose
  data slot is held says so in words. Data went first once, and a TERM there left a "stopped"
  instance with half its data. Where the folder cannot be renamed, nothing is removed. A lock file's `O_CREAT` once made
  `run.lock` again in the middle of `rmtree`, which left a folder without `instance.json` that no delete could finish.
  A file that may not be removed (`uchg`, an access control list) inside the data or the folder does not stop the rest
  (`remove_what_it_can`): the answer names each, the `.deleted-ID` folder stays while anything of the data does, and the
  same `delete` finishes once they are unlocked. No flag or list is taken off, and no link is followed (`locked_files`).
  The app no longer lists that instance, so what it says carries the command itself, with the apksim in use by its path
  (`Launcher.runnable`): an install need not put one on the PATH. The box has "Sao chép" for it (next rule).
  Such a folder (also what an earlier version's cut delete left) is removed only when no data and no backup is left for
  the id; otherwise `delete` refuses and names them. `instance-check.py` (`delete_races`) forces each moment. A lock
  order: `run.lock`, the folder's lock (`edit` takes it alone or under `run.lock`), `copy.lock`.
- **What can be done is in two lists**: `BatchAction` for the selected instances and `AppCommand` for the rest. The menu
  bar, the palette (Command-K), the details and the context menu are all made from them, so with the details hidden
  nothing is out of reach. A line of the menu bar is never disabled: SwiftUI brings a menu up to date when it opens, so the
  shortcut would still be off right after something changed. `run` does nothing when the action does not apply.
- **The palette** (`PaletteView`; the search is `ManagerCore/Palette.swift`) is a view in the window, not a panel, so the
  window stays the one that is used. `FocusKeeper` gives the insertion point back to what had it, unless something else has
  taken it by then: Command-F and Shift-Command-N close the palette and keep it (`PaletteFocusTests`). Tab and Shift-Tab
  stay in the palette. For one open instance showing its window comes before stopping it, so Command-K and Return
  does not stop it. Its field asks for the focus again once it is in a window (`Field.takeFocus`): once, on a busy start,
  it had asked before that, and what was typed went to the sidebar. Return on a line that does not apply does nothing, and deleting still asks.
- **The details** (`DetailView`) have the actions with their words and shortcuts. With nothing selected they are
  `HomePanel`: what needs attention, what is open, the Mac. An Android emulator that runs without its app
  (`Instance.didNotOpen`) is in both of the first two, and so in the list "Cần xử lý". What was folded stays folded (`Interface.Section`).
- **What an instance looks like is `Instance.mark`, what can be done with it is `Instance.state`.** They differ for that
  emulator only: it runs, so it can be stopped and is counted under "Đang mở", and its mark is the red triangle of a failed
  one, in the table, the grid, the details, the order by state and the state filter. `state` drew it a green dot beside
  "Android không cài app".
- **Names of categories and tags are the same but for case, the spaces around them and how Unicode writes an accent**
  (`String.name(in:)`): typing "hồi quy" gives the "Hồi quy" that is there, and offers no "Tạo". Accents do count, "Ma" and
  "Mã" are two names, so it is not `String.folded`, which is for searching. The spelling that is there wins; renaming a
  category may still change its case. Two that differed only so before stay two, and each is found by its exact name.
- **Return never swaps what was typed for a name with other accents** (`ChoiceField`, only where a new name may be made).
  The search folds accents, so "Ma" finds "Mã"; when the first row would be such a name, the "Tạo" row goes above it (or,
  for a value already chosen, a row that says so, by the chosen name, and only clears the field). Part of a name still
  takes the suggestion, and a name that differs only in case is the one that is there (`ReturnKeyTests`).
- **No category can be named "Chưa xếp"**, with or without its accents: that is the choice of none, and the field offers
  no "Tạo" for it even where it does not offer that choice (the batch form). The sidebar refuses it too, renaming a
  category or adding one, and says why (`String.namesNoCategory`, `StoreTests`). The field reads what is typed as it
  would be written (`label()`), so a no-break space or a zero width space in it does not make another name
  (`ReturnKeyTests`). `setCategory` does not check it, so that instances can still be put in a category of that name made
  earlier, and nor does the command line: `apksim instance create --category` takes any name.

- **The batch form is 1320x780 where there is room, and as large as the window otherwise** (`BatchSheet.room`, measured
  in `MainView`); at 1100 wide the device filters put "Chỉ máy chạy được" on a second line (`EndOrUnder`,
  `SheetSizeTests`). The room is also no wider than the window's screen (`ScreenWidth`): a window can be wider than a
  screen on its side, 945 points, and the sheet was cut on both sides there. Below 560 points for the device list, the
  level of data goes under the name. Not done: the sheet does not follow a window that moves to another screen while it
  is open, and `LibrarySheet` (900 wide) and `AssignSheet` (560), which have fixed sizes under 945, were not tried there.
- **In a suggestion a long detail gives way to the name, a short one does not** (`SuggestionList`, `SuggestionRowTests`):
  a chosen file that is not in the library has its path for a detail, and it took the name's room. Over 28 characters
  the detail is cut in the middle; up to that it and the count are whole and a long name is cut.
- **A list of suggestions in the batch form stays in sight** (`listsStayInView`): the form scrolls, and cuts off what
  hangs out of it. A list with too little room below its field, and more above, opens over the field, as many rows as fit;
  the rest scroll, and the highlighted one is kept in sight. Nothing else moves. The details panel does the same for its
  Category and Tag fields (`SheetSizeTests`); elsewhere lists open below as before.
- **The row Return would take is in sight when a list opens,** not only when the arrows move it: a list closed with Escape
  and opened again keeps its highlighted row (`SuggestionList`, `TokenFieldTests`). Not done: after the list is scrolled
  by hand, the highlighted row can be out of sight until an arrow moves it.
- **The App list closes once an app is chosen:** a row taken (`closesOnTake`), or files handed over by the file panel, a
  drop or a path (`BatchSheet.handed`, `ChoiceField.close`). `CommandTextField` has a field editor of its own because the
  editor takes the clicks while somebody types, and a click must open a closed list (`AppListTests`). Files handed over
  also drop what was typed, which Return would take for a path. The form's Category takes one value and closes its list
  too. Not done: the other token fields, Category elsewhere among them, still keep their list open after a choice.
- **At every width the window allows (from 1100) the sidebar, the list and the details are whole.** Their smallest widths
  are 220, 530 and 320, and the list's column has what its toolbar needs at 530: one button that changes the view, "+",
  and a search of 230. From 640 on there are the two-part switch and "Tạo" in words, and the search gets 250, 320 and 420.
  `NavigationSplitView` does not squeeze a column below its minimum but overflows, centred, and cuts off the sidebar and
  the details at the window's edges: an item added to the toolbar needs another one to give way.
- **Sizes are in `Style.swift`** (`Space`, `Size`, the `Font` names), not in the views. A control is 28 points high
  (`ControlBox`, `BoxFieldStyle`, `BoxButtonStyle`), and a symbol stands in a square of 20, at the start of a row
  (`RowSymbol`) and at its end (`IconButton`), so that symbols of different widths have their centers on one line.
  `Tabs` is a segmented control of apksim's own: the system's rounds its width to its parts, and ended a point away from
  the fields below it. To check a change, measure edges on a picture (`screencapture -x -o -l WINDOW`); a point off is
  easier to find so than by eye.
- **Scroll bars that are always shown lie over the content** (seen on macOS 27.2): `NSScrollView` does not make its clip
  view narrower for them. The table's (`FittingScroll.tile`) does so itself, and the other panels keep the bar inside
  their margin. `-AppleShowScrollBars Always` after the app's name shows them for that run alone.
- **The table's columns** get their widths from `ColumnFit`: as many as can be whole from the first, then the room that is
  left shared among those. AppKit's own ways to do it give the room to one column, or to all alike, and cut the rest off.
  Dragging a column to another place shares the room out again (`didDrag`, once, as it is let go).
  A width the user drags is kept in `columnWidths` and not changed again. An earlier version did not tell the user's
  widths from its own, so what it left (`earlierColumnWidths`) is wanted, but given up for a column to be whole.
- **A toolbar item that was once too wide stays in the overflow**, however narrow it gets afterwards (macOS 27.2). So each
  width of the search is a `ToolbarItem` of its own, and its field is another one at each. `CommandTextField.Typing`, kept
  by `SearchPlace`, tells the new one which Command-F was met, and where somebody was typing: without it every new field
  took the insertion point once Command-F had been pressed, and typing stopped when a width was crossed. `ToolbarSpacer` is behind `#if compiler(>=6.2)` for CI's Xcode, and
  the items sit over the column whose view declares them: the button for the details is declared in the details.
- **Return in a field with chips** (`TokenField`, `ChoiceField`) takes the first row only while something is typed or nothing
  is chosen; a row that the arrows are on is taken always. Return pressed once more after choosing used to put the first
  category in the place of the chosen one. With nothing to take, Return is the form's: it applies "Đổi category" and "Thêm
  tag" (`ChoiceField.submit`), and does nothing in the batch form, whose button is Command-Return (`ReturnKeyTests`).
  What is typed for an app is offered as a file only when it can be a path (`AppFiles.canBePath`) or finds nothing.
- **There is no View > Hide Toolbar** (`ToolbarCommands`): the search is only there, and Command-F would go nowhere.
- **The toolbar cuts off what hangs below it**, so the search tells `SearchPlace` where it is and what is highlighted, and
  the list's column draws the suggestions (`SearchSuggestions`).
- **The search** keeps 80 points for typing beside chips, and 12, the insertion point's place, while nothing is typed
  (`TokenField.typing`): so "device: Galaxy S25" is whole at 1100 with the details shown. More chips, or a longer one,
  scroll, and the newest keeps its button in sight: that takes a `scrollTo` when the width changes, because
  `defaultScrollAnchor`, with `.sizeChanges` too, stays where it was when the view gets narrower. Look at a picture for
  this: `onGeometryChange` said the chip was in sight while it was drawn cut off. The chips and the field are one layout
  with one field in it (`ChipLine`). They were a `ViewThatFits` of a line that scrolls and one that does not, each with a
  field of its own, so the Delete that made the chips fit again took the insertion point away with the field that had it.
- **The grid shares out its width** (`CardGrid`, `InstanceGrid.Cards`): as many cards as fit at 180 points, and what is
  left divided among them. A card draws again when its size changes (`setFrameSize`); with `.onSetNeedsDisplay` it kept
  its old picture. Selecting moves nothing, in the grid or the table: the actions are in the details.
- **A scroll view that reaches the toolbar** in the details leaves the toolbar's height free twice, so the heading stands
  outside it (`PanelScroll`).

**Another device** for a closed instance (`DeviceSheet`, from the details' device tab) is `instance set --device`, with the
`DevicePicker` of the new-instances form set to one choice (`isSingle`). The sheet says that the data stays and that the app may
ask to sign in again. It is not offered for an Android emulator instance or while the instance is open. `ChangeDeviceTests` has the
store's side; the sheet was looked at in a window that is never shown, and was not clicked through by hand.

**Checking it.** `--demo` fills it with made-up instances and starts nothing. What the app keeps for itself is then kept
apart, but not what AppKit keeps: the window's size, its columns and the table's go into the preferences of the bundle
id, so a demo that is made small makes the installed app small. `BUNDLE_ID=... manager/scripts/build-app.sh` builds one
with preferences of its own. (Another id for the demo's `Window` is no way out: macOS restores the windows by their id,
and an app whose last window had another id opens with none.) With
`--stuck` they stop only by force. `--behind` opens it under every other window, `--keys PIPE` takes keys, dropped files
(`drop PATH PATH...`, or `over PATH PATH...` and `leave` to hold them there) and window sizes (`size 1100x900`) from a named pipe (`KeyDriver.swift`) and `--bench` prints the time of keystrokes and scroll steps, so that none of it takes the focus. `manager/scripts/measure-capacity.py`
measures memory, CPU and first frames of N instances. `.github/workflows/manager.yml` runs the tests and the build when
`manager/`, `scripts/instance.py` or `scripts/apk_info.py` changes; ci.yml starts no Mac runner for it. Its Xcode (16.4)
is older than the one used here, and refuses some things the newer one takes.
`ApksimManagerTests` is for what needs a real view: it puts one in a window that is never shown, and asks AppKit where
the insertion point is and how wide things are. `StoreTests` gives `Store` a backend that refuses, and settings
that keep nothing: the ones it uses by itself are the app's own on this Mac (`Options.defaults`). It gives the free memory
too: GitHub's Mac has 7 GB, on which the launch of an Android emulator waits in the queue for ever.

Checked by hand on 22 December 2026: five instances of the test app on five devices created as one batch and open
together, each with its own size, ANDROID_ID and data; one stopped with the other four unaffected; the manager quit and
opened again. Not checked: bringing an instance's window to the front, the queue on a Mac that is really short of memory.

## Android emulator instances
What it is for and what it does for somebody using it: [instances.md](../instances.md#android-emulator-instances). The code is
`scripts/android_emulator.py`, which `instance.py` calls for an instance whose `kind` is `emulator`; the manager knows
only the row (`kind`, `stage`, `refusal`, `windowed`, `backup`) and the refusals' codes, for which `Fault` has the words.

- **One supervisor for each** (`android_emulator.py run JSON`) holds `run.lock`, is the emulator's parent, waits for
  Android, installs, opens the app, and writes `exit`. The launcher `emulator` replaces itself with
  `qemu-system-aarch64`, so the process id is the emulator's from start to end.
- **Whose process it is** is read from its command line (`-avd apksim_ID -port N`, in that order) and from the port
  (`adb emu avd name`), again before every signal and before Android is turned off. A number in a file alone is never
  enough. Before it installs and opens the app the supervisor asks once: the port is its own child's while that lives.
- **Ports** go from 5680 down to 5586. adb's server looks for emulators at 5554 to 5584 by itself; for those above, the
  emulator announces itself. A server started later does not know it, so the supervisor and `stop` say it again
  (`host:emulator:PORT`, what the emulator says; tried with a second server and the real emulator). A port is taken only when nothing listens on it, on both loopbacks, and no emulator's
  command line has it.
- **`-feature -WiFiPacketStream -BluetoothEmulation -Uwb`**: with them on, the emulator uses the Mac's one `netsimd`,
  and ends with SIGABRT when that goes (`netsimd` belongs to whichever emulator started it). Off, Android's Bluetooth
  service crashes and starts again for ever, so `cmd bluetooth_manager disable` is sent once Android is up.
- **An app that stops at its start is not open**: Android shows it for a moment, then its own "keeps stopping" box. The
  app must be in one process at two looks, without that box; if not, Android stays on, `stage` is `unopened` and there is
  no `first-frame`. An app that stops later is not noticed: Android's box in the window says it.
- **An APK that Android refuses** (`NotInstalled`) leaves Android on too: `stage` is `refused` and the file `refusal` has
  the reason, from Android's `Failure [...]` alone, as adb puts the files' paths before it. `REFUSALS` says what to do
  about another key, a newer version and `testOnly`; `Fault.notInstalled` has the manager's words for the same names.
  Nothing uninstalls the app: its data is its person's. The next start tries again.
- **`stop` waits before it cuts**: `emu kill` comes `CUT_SECONDS` (20) after `reboot -p` was sent and not before 60% of
  the wait. With the share alone, a `--wait 5` cut a healthy Android after 3 s, and turning off takes 4 to 6.
- **Not `am start -W`**: it waits for ever when the first start's set-up brings the home screen over the app.
  `open_app` asks again until something else than home shows twice in a row.
- **Memory.** `ri_phys_footprint` (Activity Monitor's figure) was 6.6, 6.9 and 7.6 GB where `footprint PID` said 2.7, 3.0
  and 3.7: the guest's 4 GB are in it whole as well as page by page. `stats` takes them off. The queue counts 4.5 GB.
- **The limit of two** is apksim's (`LIMIT`), over the instances of one state folder. The manager has no limit of its
  own: the third one's row says so. In its queue an emulator that waits for memory lets smaller ones pass.
- **Checked** by `scripts/android-emulator-check.py`, with stand-ins for the emulator and adb: the ports, whose process it is,
  the limit, stop, delete, backup, a refused APK, when `stop` cuts, `stop --force`. Of two starts at the same moment with
  room for one, one gets `limit`; each waits before and after it counts, so that without `start_emulator`'s lock over the
  state folder both would (tried).
- **A backup** is `cp -c` of `avd`, made beside the old one and exchanged by renames, so that a cut-short one leaves a
  whole one (`recover`), and one that fails, as on a full disk, leaves nothing of the copy. Before, `backup` of a damaged
  device was accepted and took the place of the last good copy, the one `start` had just said to restore. Now both ways
  want a `config.ini` that names the system image (`is_device`), no empty data disk and no layer over a missing one
  (`is_whole`), and every data disk that the side being replaced has (`lacks_data`). The data disks (`DATA`) are
  `userdata-qemu.img`, `encryptionkey.img` (Android's `/metadata`: without that key `/data` cannot be read) and the
  `.qcow2` over each, which takes the writes. A layer that does not begin with the four bytes of every qcow2 file counts as
  empty (`size_of`); nothing further inside a disk is looked at. The emulator makes the disks at the first start and makes a
  missing one again, empty. So a device that was never opened has none and is copied, and one started after it lost a disk
  would look whole again. `start` (`need_device`) therefore refuses it by the same tests while the backup has data
  (`was_opened`), and says to restore, or to create a new instance when `restore` would refuse as well (`can_go_back`).
  Before, that start and one `backup` replaced the last good copy by an empty phone.
- **What a first start leaves when it is cut** (emulator 36.6.11, looked at every 2 ms): in the first second
  `userdata-qemu.img` at 0 bytes, then at 12 GB, gone, and at its last size, then `encryptionkey.img` growing; both layers
  only 1.2 s after that, whole from the first look. So a backup without a layer has nothing of anybody's in it and keeps no
  device from opening. A device that was opened kept all four disks through starts that were killed 0.2, 0.7, 1.2, 2 and 4 s
  after the emulator began. A first start that is cut in the few milliseconds at 0 bytes leaves a device that is opened
  and never comes up (adb still offline after 5 minutes, nothing written to the layer), with or without a backup.
- **The manager and backups.** It asks before one takes the place of another (`Interface.backUp`), for one instance and for
  many, and its question about deleting says that the backup goes too. Both questions hold the instances as they were
  when asked (`Question`): one that stops while the box is open is not in its words, so it is neither deleted nor backed
  up over. Before, the button looked at the selection again.
- **The box about forcing a stop** holds its list the same way (`Question.force`). `Store.stuck` keeps each instance that
  would not stop until it was asked about or stops, so one that gets stuck while a box is open is not ended by that box's
  button and is asked about in the next one (`Questions`), half a second after. Before, the button took all of `stuck`,
  and "Để chạy tiếp" forgot all of it.
  `Question.why` is its text, made as "What apksim refuses" below says.

Measured on 23 December 2026, emulator 36.6.11, an M5 Ultra under load (40 to 75): Android up in 30 s, the test app open in
27 to 34 s, a large app in 41 s; stop 4 to 6 s; a backup of 2.9 GB 0.2 s; two open at once, and one went on when the other stopped.
Green video: looked for once in the emulator's release notes and closed issues up to 36.6.11, where nothing matches.
