# The instance manager: a Mac app over apksim instance

- PR: #6, #79 (the box about forcing a stop), #87 (narrow windows, that box's words), #89 (Delete in the search),
  #94 (which instance a box means, and why something failed)
- Why: up to 200 instances are made, opened, watched and closed from one window, in Vietnamese.
- Behavior to keep:
  - The manager works only through `apksim instance`: quitting it leaves instances running, and opening it finds them.
  - Opening goes through a queue, with limits on how many start at once, run, and leave how much memory to the Mac.
  - "Buộc dừng" ends only the instances its box named that still have not stopped. One that gets stuck while a box is
    open is asked about after it.
  - The boxes about deleting, replacing a backup, restoring and "Buộc dừng" name one instance, or say how many and name up
    to five. A name that two instances have gets the end of the id.
  - An instance that was opened, or got another backup, while the box about it was open is not deleted, backed up over or
    restored, and a box names it with the reason. The others are done.
  - What apksim would not delete, back up, restore or save is told in a box that stays until it is closed, with the
    instances and each reason once. A reason that differs only by each instance's id is one reason, shown as the first
    one's.
  - The built app carries apksim's `LICENSE` and `NOTICE` in its `Resources`. It holds no code of anybody else's.
  - Reasons are in Vietnamese. One the manager does not know is shown as it came.
  - At every width the window allows (from 1100), the sidebar, the list and the details are whole: the toolbar over the
    list gives way, and the window does not get a larger minimum.
  - At those widths a filter of usual length ("device: Galaxy S25") is whole in the search while nothing is typed beside
    it. More filters, or a longer one, scroll, and the newest keeps the button that removes it in sight, after the window gets narrower too.
  - Delete in the empty search removes the filters one after another, at every width: the insertion point stays.
  - A change under `manager/` alone starts no `startup-gate`, and `manager.yml` tests it.
- Touches:
  - Upstream files changed:
    - `scripts/ci-changes.sh`: `manager/` and `manager.yml` in `linux_only`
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
