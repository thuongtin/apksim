# The manager has the bundle id com.thuongtin.apksim.manager and an icon

- PR: #22
- Why: the app is this fork's, and in the Dock it had the blank icon of an app without one.
- Behavior to keep:
  - The bundle id is `com.thuongtin.apksim.manager`; the core's Java package stays `dev.apksim`, which is upstream's.
  - The first launch copies the settings saved under `dev.apksim.manager` that the new id lacks. It overwrites nothing,
    deletes nothing and happens once. Instances are not in the settings and stay where they are.
  - The icon is drawn by a script at build time, in every size from 16 to 1024 pixels: several devices side by side on a
    dark tile, which can be told at 16 pixels. No Android robot.
- Touches:
  - New files of the fork:
    - `manager/scripts/make-icon.swift`: draws the icon
    - `manager/Sources/ManagerCore/EarlierSettings.swift`: brings the settings
    - `manager/Tests/ManagerCoreTests/EarlierSettingsTests.swift`: its test
- Proof:

  ```bash
  (cd manager && swift test --scratch-path .build/tests)
  bash manager/scripts/build-app.sh
  ```
- On upstream sync: nothing here is upstream's.
- Depends on: `instance-manager.md`
