# The instance manager: a Mac app over apksim instance

- PR: #6, #79 (the box about forcing a stop)
- Why: up to 200 instances are made, opened, watched and closed from one window, in Vietnamese.
- Behavior to keep:
  - The manager works only through `apksim instance`: quitting it leaves instances running, and opening it finds them.
  - Opening goes through a queue, with limits on how many start at once, run, and leave how much memory to the Mac.
  - "Buộc dừng" ends only the instances its box named that still have not stopped. One that gets stuck while a box is
    open is asked about after it.
  - A change under `manager/` alone starts no `startup-gate`, and `manager.yml` tests it.
- Touches:
  - Upstream files changed:
    - `.github/workflows/ci.yml`: `manager/` and `manager.yml` in `linux_only`
    - `AGENTS.md`: the line of `manager.md` in the index
    - `docs/internals/scripts-docs-ci.md`: `manager.yml`
  - New files of the fork:
    - `.github/workflows/manager.yml`
    - `docs/internals/manager.md`
    - `manager/Package.swift`
    - `manager/scripts/build-app.sh`
- Proof: on a Mac with Xcode; the second command builds the app without installing it:

  ```bash
  swift test --package-path manager
  bash manager/scripts/build-app.sh
  ```
- On upstream sync: everything but the three files above is new, so a conflict is only there: keep upstream's list and
  add `manager/` to it again. Droppable only on the owner's word.
- Depends on: `instance-command.md`
