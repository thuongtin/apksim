# An instance is an adb device of its own, under a serial that stays the same

- PR: #20
- Why: the Android CLI and adb could not reach an instance opened from the manager, so nothing could drive several of
  them at once.
- Behavior to keep:
  - An open instance is listed by `adb devices`, by default, for new instances and those saved before the switch;
    `create --no-adb`, `set ID --adb on|off` and the manager's switch turn it off or on from the next start.
  - `list --json` says `adb` and `adbSerial`; the manager shows the serial and copies it.
  - An instance asks for the same emulator place each time; more than sixteen instances share places evenly. A place somebody else has is never taken, and only the
    instance's own serial is ever sent to the adb server.
  - With all sixteen emulator places taken it is `localhost:PORT`, connected at the start and disconnected at the end.
  - The adb ports are on loopback only.
  - `--adb emulator` alone is as upstream has it: lowest free place, and an error when there is none.
- Touches:
  - Upstream files changed:
    - `apksim`: `--adb emulator:N`, its check, the usage text and `--avd` beside it
    - `runtime/src/main/java/dev/apksim/AdbServer.java`: `startEmulator(int first)`, `emulatorPort`, `told`
    - `runtime/src/main/java/dev/apksim/EmulatorConsole.java`: `askServer`, split out of `announce`
    - `runtime/src/main/java/dev/apksim/Main.java`: `emulator:N`
    - `runtime/src/main/java/dev/apksim/Standby.java`: the halt hooks also run when a warm launch's client goes away
    - `scripts/adb-emu-check.py`: `one_place`, the cases of `emulator:N`
    - `docs/internals/adb.md`: `emulator:N` and the taken port that looks free
    - `website/docs/adb-device.md`: `emulator:N`, and that the port has no password
    - `website/docs/devices-and-launch-options.md`: the option's row
- Proof: the second on a Mac with an adb server, by hand:

  ```bash
  python3 -B scripts/instance-check.py
  python3 -B scripts/adb-emu-check.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: if upstream lets `--adb emulator` take a serial, use its form in `scripts/instance.py` and drop
  `emulator:N`. An edit to `startEmulator` upstream needs both forms checked.
- Depends on: `instance-command.md`, `instance-manager.md`, `instance-windows.md`
