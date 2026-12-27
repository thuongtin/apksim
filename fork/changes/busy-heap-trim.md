# An app that never stops drawing gives back its launch's heap once

- PR: #142 on thuongtin/apksim
- Why: the heap is trimmed when the screen has been still for 3 seconds. A large video app draws on every frame, so about
  half a gigabyte its launch had left stayed for as long as it was open.
- Behavior to keep:
  - One full collection, the first time from a minute after the first frame on that more than 512 MB of heap is in use and
    no input came for 5 seconds, in an app that was never idle. A smaller app, or one with an idle moment, sees no difference.
  - HeapTrim's native side is set up before that collection, or the old generation's pages are not given back.
  - A collection for memory pressure while the app is in use counts as that one only once it is due (a minute after the
    first frame); an earlier one does not.
  - It drops only the decoded DEX caches: the APK's ZipFiles stay open, as the app may be reading from them.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Host.java`: `Memory.tick`, its `BUSY_TRIM_*` fields and `everIdle`
    - `runtime/src/main/java/dev/apksim/HeapTrim.java`: `collectBusy`
    - `runtime/src/main/java/dev/apksim/HeapTrimCheck.java`, `scripts/check-heap-trim.sh`: the `busy` case
    - `scripts/check-memory-pressure.sh`: the busy trim after an early pressure collection
    - `runtime/src/main/java/dev/apksim/AppClasses.java`: `trimDexCaches`
    - `docs/internals/host.md`, `launch.md`
- Proof: `./apksim --headless` with `-Dapksim.busyTrimMB=1 -Dapksim.busyTrimMs=5000` and an app that animates all the time
  prints `never idle: collected in`; with the defaults a small app does not. `scripts/check-heap-trim.sh` (its `busy` case) for
  the native side; `scripts/check-memory-pressure.sh` for a pressure collection before the busy trim is due.
- On upstream sync: keep it beside upstream's idle trims. Drop it when upstream trims an app that is never idle.
- Depends on: none.
