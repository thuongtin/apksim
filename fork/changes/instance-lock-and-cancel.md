# `delete` does not look like a running instance, and a late cancel says what was done

- PR: #156, on thuongtin/apksim
- Why: `delete` held `run.lock` while it waited for a push, so `list` and `start` took the instance for running; a
  cancel after the commit of `backup` or `restore` said "cancelled" with code 130 although the data was the new one.
- Behavior to keep:
  - `delete` does not hold `run.lock` while it waits for a push, and waits no longer than 5 s
  - a signal that arrives from the commit of a `backup` or `restore` on does not report that one as cancelled
- Touches:
  - Upstream files changed:
    - `scripts/instance.py`: `delete`, `keep`, the `backup` and `restore` loop of `main`
    - `scripts/app_data.py`: `backup`, `restore`
    - `scripts/android_emulator.py`: `exchange`, `backup`, `restore`
    - `scripts/instance-check.py`: `cut_off`
    - `docs/instances.md`: "Backup"
  - New files of the fork: none
- Proof: `python3 scripts/instance-check.py` and `python3 scripts/android-emulator-check.py`
- On upstream sync: keep the lock order `run.lock`, `copy.lock`, `push.lock`, and `committing` right before the rename
  that puts the new data in place.
