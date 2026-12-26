# A data slot stays its instance's whatever the app does to its `.lock`

- PR: #90, on thuongtin/apksim
- Why: the lock of a data slot was a POSIX lock on `.lock` in the app's own data folder. It ends when its process closes any
  descriptor of the file, and the app's file calls are this process's: `adb pull /data/data/PKG` ended it, and so did an app that
  deletes everything in its folder. The next launch of the app then ran on the same data, one with `--fresh` emptied it
  under the running app, and `apksim instance list` lost that app's PID, port and adb serial.
- Behavior to keep:
  - After the slot's `.lock` is read, deleted, or replaced by a link, another launch of the app still gets another slot, and
    `apksim instance` still knows the running app and does not delete its data.
  - An apksim from before this change (another checkout, an older release) knows only the first lock, the slot's `.lock`. On
    the same state folder, it and one that locks both keep each other out as long as that first lock is whole, no longer.
  - `ctl.py erase`, `apksim instance delete`, `crawl.py --keep-data`, serve, beam and the sweep of replay slots leave a slot alone
    while either lock is held, and looking at a slot's locks does not end them.
- Not done:
  - Between an apksim from before this change and one with it, on the same state folder, a first lock that the app ended or
    deleted is still lost: the older one never looks at the second, and holds none that the newer one could see. Whichever
    comes next then runs on the same data. Only two that both have this change are safe from it.
  - Moving a served session to a visitor's Mac (`Session.holdsOpen`) still wants the slot's own `.lock` open in the app's
    process, and refuses when the app deleted it.
  - Browser profiles have a lock of their own (docs/internals/browser.md), which no app can reach.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Storage.java`: `takeSlot`
    - `runtime/src/main/java/dev/apksim/ReplayPlan.java`: the sweep of old replay slots
    - `runtime/src/main/java/dev/apksim/FlightRecorder.java`: `cloneDevice`
    - `runtime/src/main/java/dev/apksim/serve/Serve.java`: `copyHeld` and the sweeps (`locked` is gone)
    - `runtime/src/main/java/dev/apksim/serve/Session.java`: `eraseSlot`
    - `runtime/src/main/java/dev/apksim/serve/BeamStore.java`: `save`, `writeBack`, `forgetLocked`
    - `runtime/src/main/java/dev/apksim/serve/DeviceHandoff.java`, `runtime/src/main/java/dev/apksim/serve/SlotPack.java`
    - `scripts/ctl.py`: `open_locks`, `hold`, `in_use`; `scripts/crawl.py`: `KeptSlot`
    - `scripts/instance.py` (`slot_holder`, `delete`), `scripts/instance-check.py`, `scripts/run-quick-checks.py`
    - `docs/internals/storage-and-device.md`, `docs/internals/scripts-docs-ci.md`, `docs/crawl.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/SlotLock.java`
    - `runtime/src/main/java/dev/apksim/SlotLockCheck.java`
    - `scripts/check-slot-lock.sh`
- Proof:

  ```bash
  scripts/check-slot-lock.sh
  python3 -B scripts/instance-check.py
  python3 scripts/crawl-data-check.py
  ```
- On upstream sync: drop this change when upstream passes the proof without it. A new caller that opens a slot's `.lock` by
  itself must use `SlotLock` or `ctl.py` instead.
  A new reader of a slot that only looks (upstream's `Storage.peekDataDir`, 701b4e72) asks `SlotLock.held`.
- Depends on: none.
