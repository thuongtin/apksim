# `apksim instance delete` takes all of an instance or none, whatever meets it

- PR: #159, on thuongtin/apksim
- Why: a `start` or `backup` that had read `instance.json` made `run.lock` again while the delete removed the folder. The
  delete then failed with the instance half gone, without `instance.json`, and no later delete could finish it.
- Behavior to keep:
  - The last step of a delete renames the folder to `.deleted-<id>` before removing it, so nothing can be made in it.
  - What meets a delete that has passed its checks is told `no instance <id>`; before that the delete can still refuse,
    and the instance is whole.
  - A delete that was cut short is finished by the next one, also a folder an earlier version left without
    `instance.json`.
  - A second delete that waited for a push says in words that the instance is gone.
  - A cancel as an emulator's backup or restore writes `stage` leaves no `stage` behind.
  - The manager says the delete's two refusals in Vietnamese.
- Touches:
  - Upstream files changed:
    - `scripts/instance.py`: `delete`, `delete_emulator`, `deleting`, `throw_away`, `finish_delete`, `closed_lock`,
      `copying_what`, `data_lock`, `load`, `view`
    - `scripts/android_emulator.py`: `backup` and `restore` write `stage` inside their `try`
    - `scripts/instance-check.py`: `delete_races`
    - `scripts/android-emulator-check.py`: the cancel as `stage` is written
    - `manager/Sources/ManagerCore/CoreWords.swift` and its test: the two sentences
- Proof: `python3 scripts/instance-check.py` and `python3 scripts/android-emulator-check.py`
- On upstream sync: keep every file of the folder behind the rename, and `run.lock` held until it is gone.
