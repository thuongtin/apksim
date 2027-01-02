# An app's device protected storage is kept

- PR: #189 on thuongtin/apksim
- Why: what an app wrote through `createDeviceProtectedStorageContext()` was gone at the next launch (default engine), or
  was the same folder as its other data (ART). Push, job and direct boot libraries keep state there.
- Behavior to keep:
  - Files, preferences and databases there are still there after quit and relaunch, and go with `--fresh`, erase and delete.
  - The two areas are two folders: the same name in both is two files.
  - A file open in either is named in `/proc/self/fd` by the path the app knows it by.
  - A slot written by a build from before opens with nothing lost; on ART its device protected folder starts as a copy
    of the app's data, and that copy leaves half of the quota and of the entries free (else only preferences and
    databases, else nothing): a slot near the quota loses a whole session.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/AppDataSlot.java`: `take`, `protectedDir`
    - `runtime/src/main/java/dev/apksim/FlightRecorder.java`: the checkpoint's open databases
    - `runtime/src/main/java/dev/apksim/DevicePaths.java`, `native/devicepaths.c`: the folder among the app's own
    - `art/src/dev/apksim/art/GuestFiles.java`: the second data folder, `save`, `restore`, `moveDatabase`, the quota's
      lowering property
    - `art/src/dev/apksim/art/Main.java`: `--jvm -Dapksim.art.slotQuota=BYTES`
    - `art/src/dev/apksim/art/AndroidContext.java`, `Contexts.java`, `Database.java`, `FileOperations.java`,
      `PreferenceFiles.java`: the context's storage area
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeApp.kt`, `testapks/composeapp/app/src/main/AndroidManifest.xml`
    - `docs/internals/storage-and-device.md`, `scripts-docs-ci.md`
  - New files of the fork:
    - `scripts/storage-areas-check.py`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/StorageAreasReceiver.kt`
- Proof: `scripts/storage-areas-check.py STATE_DIR APK` and the same with `--engine art`.
- On upstream sync: upstream may keep the area itself; keep one folder for it, and move what the fork's slots have
  (`<slot>.device/user_de`, and the `.apksim_device_protected___...` folder in ART images) rather than dropping it.
- Depends on: none.
