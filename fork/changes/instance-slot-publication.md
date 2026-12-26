# Publish complete instances and recover interrupted slot writes

- PR: #134, on thuongtin/apksim
- Why: A kill could leave a visible instance without its description. A failed write could leave part of a file
  taking up the space needed to retry, or a permission change that never reached the disk.
- Behavior to keep:
  - Publish only complete ID folders. A killed edit leaves the last description and a retry cleans up the temporary file.
  - Keep old file formats and both locks. Clean only recognized temporary metadata files under both locks.
  - Sync the new settings, locales, install identity, install times and permissions before replacement (not the
    boot clock, which is written from the frame loop). Report unsaved permission
    changes (including allow and deny) and retry the latest state after a failure. Only the default process writes
    permissions: a child's snapshot may predate a grant.
  - Before training, reclaim a dead trainer's partial framework cache without touching a live writer.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SlotDevice.java`, `PermissionStore.java`, `Permissions.java`: publish and retry
    - `runtime/src/main/java/dev/apksim/SlotLock.java`: reclaim interrupted writes
    - `scripts/instance.py`, `android_emulator.py`: staging, final device path, edit cleanup
    - `scripts/train.sh`, `scripts/check-train-status.sh`, `docs/internals/launch.md`: partial cache cleanup
    - `scripts/run-quick-checks.py`, `scripts/permission-persist-check.py`: check publication and command results
    - `docs/instances.md`, `docs/internals/storage-and-device.md`, `docs/internals/scripts-docs-ci.md`
  - New files of the fork:
    - `scripts/instance-durability-check.py`, `scripts/check-slot-writes.py`, `scripts/SlotWriteCheck.java`
- Proof: `scripts/check-train-status.sh`, `python3 scripts/instance-durability-check.py`, `python3 scripts/check-slot-writes.py`, `scripts/check-slot-lock.sh`,
  `python3 scripts/instance-check.py`, `python3 scripts/android-emulator-check.py`
- On upstream sync: preserve the lock order and the library sweep's staging namespace. Drop only once the same
  interruption and retry checks pass without the change.
- Depends on: instance-command, instance-kept-apks, slot-lock-beside-data
