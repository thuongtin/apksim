# An instance can be any real device of the catalogue, chosen in the manager or by name

- PR: #26
- Why: an instance could only be one of apksim's few own devices, while `apksim devices` knows 25,000 real ones.
- Behavior to keep:
  - `instance create --device` takes a catalogue name (`BRAND/DEVICE` or `BRAND/DEVICE/MODEL`), saves the catalogue's
    spelling with the model code, the usual one too, and hands that to `--device` at every start: a later catalogue does not
    change a device that was created. It asks once, at creation; opening asks nothing and rewrites no saved instance.
  - A device the catalogue does not have or cannot run is refused with the catalogue's own words.
  - The manager's form searches the catalogue a page at a time and says how much is known of each device. It never says
    that one is the same as the real device.
  - Without the `devices` command, or with another `format`, both do as before it: the manager shows the old list and
    says so, the command knows its own devices and sizes.
  - The manager fetches the list of model codes only when its button is pressed.
- Touches:
  - New files of the fork:
    - `manager/Sources/ApksimManager/DeviceBrowser.swift`
    - `manager/Sources/ApksimManager/DevicePicker.swift`
    - `manager/Sources/ManagerCore/DeviceSearch.swift`
    - `manager/Sources/ManagerCore/SampleDevices.swift`
- Proof:

  ```bash
  python3 -B scripts/instance-check.py
  (cd manager && swift test)
  ```
- On upstream sync: if upstream adds a device catalogue, keep one: `scripts/instance.py` (`Devices`) and the manager
  (`DeviceAnswer`) read only `apksim devices --json` with `format` 1.
- Depends on: `instance-command.md`, `instance-manager.md`, `instance-windows.md`
