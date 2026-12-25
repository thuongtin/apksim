# An instance can be Google's Android emulator, for an app that does not run in apksim

- PR: #63, #77, #91, #96
- Why: some apps check their own code as it runs, and close in apksim, where native code is changed to run on macOS. They
  have to run unmodified somewhere, and nothing here may hide a change from them.
- Behavior to keep:
  - `create --emulator` (`kind` `emulator` in `instance.json`) makes an instance that the Android SDK's own emulator runs.
    An instance without `kind` is as it was, in its file, its row and its launch.
  - The app sees an emulator: the model and the build are the emulator's, only the display has the size of `galaxy-a56`.
    Terms, ages and sign-ins are left for the person using it.
  - Nothing is installed or upgraded in the SDK, the adb server is not stopped, and `netsimd` is not used.
  - Two open at a time; the manager's queue counts 4.5 GB for each.
  - `stop` and `delete` act only on the emulator the instance opened: process id, virtual device's name and port are
    looked at right before, and a process id used again is refused. A port somebody has is never taken.
  - A plain `stop` leaves Android at least 20 seconds to turn off before it closes the emulator over it.
  - An APK that Android refuses leaves Android on, with the reason in the row (`stage` `refused`, `refusal`). Nothing
    uninstalls the app or deletes its data.
  - The manager asks before a backup takes the place of another, and says that deleting takes the backup too.
  - Both questions act only on the instances they named or counted when asked, not on one that stopped since.
  - A proxy still means that the instance does not open, and so does `APKSIM_BROWSER_PROXY`.
  - A backup goes back into its own instance only. There is no clone.
  - A virtual device whose files show that it is damaged is not backed up, so the backup there stays, and such a backup is
    not put back: `config.ini` missing or without the system image's name, a data disk that is empty or (a `.qcow2`) does
    not begin as one, or a data disk missing that the other side has. The refusal says that the other side stays, in the
    manager too (`CoreWords`). A device that was never opened has no data disks and is backed up. A copy that fails leaves
    both as they were and nothing beside them.
  - Such a device is not opened either while there is a backup with data: the emulator would make a lost disk again, empty,
    and the next backup would replace the good one. The refusal says to restore the backup, or to create a new instance when
    the backup cannot be put back. A device without a backup, or with one from before its first start, opens as before.
- Not done:
  - Damage inside a data disk is not seen, beyond the first four bytes of a `.qcow2`. There is one backup, so such a device
    takes its place. The same goes for a disk that was lost, and made again empty, in a start before this was refused.
  - A backup whose `about.json` cannot be read counts as none: `start` does not protect it.
  - A device whose first start was cut in the few milliseconds while `userdata-qemu.img` had 0 bytes is opened and never
    comes up. It has nothing in it: create a new instance.
- Touches:
  - Upstream files changed:
    - `docker/scripts.list`, `scripts/package-release.sh`: `android_emulator.py` beside `instance.py`
    - `scripts/run-quick-checks.py`: the check
    - `docs/internals/adb.md`: where the emulator instances' ports are
    - `docs/internals/scripts-docs-ci.md`: the check
  - New files of the fork:
    - `scripts/android_emulator.py`
    - `scripts/android-emulator-check.py`
- Proof: the first two have stand-ins; by hand, `create --emulator`, `start`, `backup`, `restore --yes`, `stop`, `delete`
  with the SDK's emulator:

  ```bash
  python3 -B scripts/android-emulator-check.py
  python3 -B scripts/instance-check.py
  swift test --package-path manager
  ```
- On upstream sync: a file that lists `instance.py` for a package needs `android_emulator.py` too. When the emulator's
  command line or the options `-feature -WiFiPacketStream -BluetoothEmulation -Uwb` change, `RUNNING` and `OPTIONS`
  follow.
- Depends on: `instance-command.md`, `instance-manager.md`, `instance-adb.md`, `instance-split-apks.md`
