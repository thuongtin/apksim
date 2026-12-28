# `apksim instance delete` takes all of an instance or none, whatever meets it

- PR: #159, on thuongtin/apksim
- Why: a `start` or `backup` that had read `instance.json` made `run.lock` again while the delete removed the folder. The
  delete then failed with the instance half gone, without `instance.json`, and no later delete could finish it.
- Behavior to keep:
  - A delete first renames the folder to `.deleted-<id>`, then removes the data slot, the browser's folder and the folder.
    Ended by a signal before the rename the instance is whole, after it no command opens it. Where the rename fails,
    nothing is removed.
  - What meets a delete that has passed its checks is told `no instance <id>`; before that the delete can still refuse,
    and the instance is whole.
  - A delete that was cut short is finished by the next one: the data is found by the id, under the data's locks.
  - A folder without `instance.json` is removed only when no data slot, browser folder or backup is left for its id;
    otherwise the delete refuses, removes nothing and names them.
  - A second delete that waited for a push says in words that the instance is gone.
  - A cancel as an emulator's backup or restore writes `stage` leaves no `stage` behind.
  - The manager says the delete's three refusals in Vietnamese.
- Touches:
  - Upstream files changed:
    - `scripts/instance.py`: `delete`, `delete_emulator`, `deleting`, `throw_away`, `finish_delete`, `data_left`,
      `remove_data`, `closed_lock`,
      `copying_what`, `data_lock`, `load`, `view`
    - `scripts/android_emulator.py`: `backup` and `restore` write `stage` inside their `try`
    - `scripts/instance-check.py`: `delete_races`
    - `scripts/android-emulator-check.py`: the cancel as `stage` is written
    - `manager/Sources/ManagerCore/CoreWords.swift` and its test: the three sentences
- Proof: `python3 scripts/instance-check.py` and `python3 scripts/android-emulator-check.py`
- On upstream sync: keep the rename ahead of every removal, `run.lock` held until the folder is gone, and
  `KEPT` naming every folder of an instance that holds data.
