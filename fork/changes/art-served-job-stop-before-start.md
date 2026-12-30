# ART: a served job stopped before it has started stops once it has

- PR: #168, on thuongtin/apksim
- Why: on `--engine art`, a secondary process's job is registered before its parameters exist, so a stop arriving in
  between passed null to `stopForAnother` (NullPointerException).
- Behavior to keep:
  - A stop that comes while the job starts is applied after the start, with the first reason given.
- Touches:
  - Upstream files changed:
    - `art/src/dev/apksim/art/ArtProcesses.java`: `ServedJob`
    - `scripts/art-check.py`
  - New files of the fork:
    - `art/test/dev/apksim/art/ServedJobTest.java`
- Proof: `ServedJobTest`, in `scripts/art-check.py`.
- On upstream sync: drop this change when upstream passes the proof without it.
