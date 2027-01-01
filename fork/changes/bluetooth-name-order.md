# The Bluetooth adapter has the device's name whichever way the app asks first

- PR: #184, on thuongtin/apksim
- Why: an app whose first question about Bluetooth was `BluetoothAdapter.getDefaultAdapter()` got an adapter named
  `DefaultBluetoothDeviceName` for the whole run, and one where the device has no Bluetooth. Deferred setup ran in the shadow
  class's static initializer, inside that adapter's constructor, and named a second adapter the first then replaced.
- Behavior to keep:
  - The first `getDefaultAdapter()` and the first `BluetoothManager.getAdapter()` give an adapter with the device's name, and a
    name the app sets with `setName` is read back both ways. In `attachBaseContext`, before the setup, the name is the
    device's too: apksim writes no name into the adapter, `getName` answers the app's or else the device's.
  - A device without `android.hardware.bluetooth` has no adapter, whoever asks first.
  - Bluetooth is still set up only when first used, unless `--bluetooth`, `--ble` or a test run asks at start.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Bluetooth.java`: setup before the adapter is made, under its monitor; the name
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeApp.kt`: asks both ways
  - New files of the fork:
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`: what it asks
    - `docs/internals/device-profiles.md`: how it works
    - `scripts/check-device-identity.py`: the check
- Proof:

  ```bash
  python3 scripts/check-device-identity.py
  ```
- On upstream sync: deferred setup that makes or changes a framework object must run before the framework's own call, not from
  a shadow's static initializer.
- Depends on: `instance-change-device.md`
