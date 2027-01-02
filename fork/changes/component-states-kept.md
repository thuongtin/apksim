# Component enabled states survive closing the app

- PR: #191, on thuongtin/apksim
- Why: what an app set with `setComponentEnabledSetting` was kept in memory only, so each launch began with the
  manifest's states. A device keeps the state with the install. An app that disables one of its components to mark the
  install, and reads "my data says disabled, the system says default" as data restored on another phone, found that at
  every launch and registered as a new device each time.
- Behavior to keep:
  - Opened again on the same data, `getComponentEnabledSetting` and the package's lists of components answer in
    `Application.onCreate` what the app last set, on the default engine (`<slot>.device/component-states`) and on ART
    with `--data-slots NAME` (in the slot's image).
  - The change is on disk before the call returns on the default engine; ART saves its slot as it saves the files.
  - `setComponentEnabledSettings` (API 33) validates empty lists, state ranges, duplicates, `DONT_KILL_APP` conflicts and
    declared classes before applying any entry, and is kept like the single call. Both engines reject states outside
    0..4 and ignore the application-only states `DISABLED_USER` (3) and `DISABLED_UNTIL_USED` (4) for components.
  - A state set back to the default is forgotten, and the file goes with the last one. A component the installed version
    no longer declares has no state. A corrupt file is ignored and the app opens; an unreadable file is not overwritten
    during that session. `SlotLock` sweeps abandoned `component-states.*.tmp` files. `--fresh` clears the states.
  - An ART slot without a state is written in the older format, so older builds still open it.
- Limits: a launch still starts the activity the manifest chooses, not a launcher alias the app enabled; the default
  engine does not keep the application's own enabled state; secondary processes and other apps in the manager's shared
  JVM save none; ART without a named slot keeps none.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`
    - `runtime/src/main/java/dev/apksim/AppDataSlot.java`
    - `runtime/src/main/java/dev/apksim/SlotDevice.java`
    - `runtime/src/main/java/dev/apksim/SlotLock.java`: sweeps abandoned `component-states.*.tmp` files
    - `scripts/check-slot-writes.py`: verifies `component-states.*.tmp` sweep
    - `runtime/src/main/java/org/robolectric/android/controller/ActivityController.java`: its own enabling of an
      activity is not saved
    - `art/src/dev/apksim/art/Packages.java`, `DataSlot.java`, `AppRestarts.java`
    - `art/test/dev/apksim/art/DataSlotTest.java`
    - `docs/internals/storage-and-device.md`, `scripts-docs-ci.md`, `docs/art.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/ComponentStates.java`
    - `testapks/component-fixture/`: the app the check launches
    - `scripts/component-state-check.sh`
- Proof: `scripts/component-state-check.sh`, by hand on the Mac (after `scripts/build-art.sh`); its expected lines are
  those of an Android 16 emulator for the same fixture.
- On upstream sync: drop this change when upstream passes the proof without it.
