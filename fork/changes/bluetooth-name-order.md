# The Bluetooth adapter has the device's name whichever way the app asks first

- PR: #184, on thuongtin/apksim
- Why: an app whose first question about Bluetooth was `BluetoothAdapter.getDefaultAdapter()` got an adapter named
  `DefaultBluetoothDeviceName` for the whole run, and one where the device has no Bluetooth. Deferred setup ran in the shadow
  class's static initializer, inside that adapter's constructor, and named a second adapter the first then replaced.
- Behavior to keep:
  - The first `getDefaultAdapter()` and the first `BluetoothManager.getAdapter()` give an adapter with the device's name, and a
    name the app sets with `setName` is read back both ways.
  - A device without `android.hardware.bluetooth` has no adapter, whoever asks first.
  - Bluetooth is still set up only when first used, unless `--bluetooth`, `--ble` or a test run asks at start.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Bluetooth.java`: setup before the adapter is made, under its monitor
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`, `ComposeApp.kt`: asks both ways
    - `docs/internals/device-profiles.md`: how it works
  - New files of the fork:
    - `scripts/check-device-identity.py`: the check
- Proof:

  ```bash
  python3 scripts/check-device-identity.py
  ```
- On upstream sync: deferred setup that makes or changes a framework object must run before the framework's own call, not from
  a shadow's static initializer.
- Depends on: `instance-change-device.md`
