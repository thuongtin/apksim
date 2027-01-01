# An instance can be given another device, and a named Samsung goes by the name it is sold under

- PR: #182, on thuongtin/apksim
- Why: an instance's device could only be chosen when it was made, so one made without a named device could not become one
  without losing its data. And a named Samsung's Settings and Bluetooth name was its model code (`SM-A566B`), where the device
  is called after its model's sales name.
- Behavior to keep:
  - `apksim instance set ID --device D` takes what `create --device` takes, refuses an open instance and an unknown name, and
    changes only `device` in `instance.json`: data, APK, `ANDROID_ID`, serial and phone identity stay, and the old name gives
    the old device back.
  - ApksimManager offers it for a closed apksim instance, with the new-instances form's device picker set to one choice, and
    says before saving that the app may ask to sign in again.
  - Settings' `device_name` and the Bluetooth adapter's name of a named Samsung are its `hw.name` ("Galaxy A56 5G"), with the
    source in `devices.tsv`; `Build.MODEL` stays the model code. A device with no sourced name keeps the model.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Bluetooth.java`, `DeviceSettings.java`, `DeviceIdentity.java`: the name
    - `docs/internals/device-profiles.md`, `docs/internals/storage-and-device.md`, `docs/internals/control-commands.md`: the name
      and `device_name`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`: the adapter's name, for the check
  - New files of the fork:
    - `manager/Sources/ApksimManager/DeviceSheet.swift`, `manager/Tests/ApksimManagerTests/ChangeDeviceTests.swift`
    - `runtime/src/main/java/dev/apksim/DeviceCatalog.java`, `DeviceFigures.java`, `runtime/src/main/resources/dev/apksim/devices.tsv`: `hw.name`
    - `scripts/instance.py`, `scripts/instance-check.py`, `scripts/check-device-identity.py`: the command and the checks
    - `manager/Sources/ApksimManager/Store.swift`, `DevicePicker.swift`, `DetailTabs.swift`: the change in the window
- Proof:

  ```bash
  python3 scripts/instance-check.py
  python3 scripts/check-device-identity.py --table-only
  (cd manager && swift test)
  ```
- On upstream sync: a new surface that tells the device's name takes `DeviceIdentity.deviceName()`. A new Samsung device in
  the table needs its `hw.name`, which the check asks for.
- Depends on: `default-device.md`, `instance-command.md`, `instance-device-picker.md`
