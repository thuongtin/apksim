# A snapshot run writes only its own state folder, not the one around it

- PR: #140, on thuongtin/apksim
- Why: `snapshot.py` gives each run a state folder inside the real one (`APKSIM_HOME` and `-Dapksim.cacheRoot`). A real
  state folder outside the home folder had no other rule over it, so the app could write its `instances`, `app.aot`,
  `testapp-*`, training's files, `cache/`, `browser/` and more, some of which runs unsandboxed later.
- Behavior to keep:
  - When the overriding `-Dapksim.cacheRoot` is the launch's own state folder, the app can write nothing else of the
    folder above it (but for the temp folder and other ordinary exceptions of the profile), and no output option reopens
    that folder's `instances`, `app.aot`, `testapp-*`, training's files, `cache/cds` or `cache/maestro-classes`.
  - Not done: in such a run the flight recorder keeps no sealed passwords (it says so), and screenshots or recordings
    without an explicit path cannot be saved. `secrets/` and `screenshots/` are found beside the outer `cache/`.
- Touches:
  - Upstream files changed:
    - `apksim`: the sandbox profile, beside the outer `browser/` rule
    - `scripts/check-sandbox-writes.sh`: the cases for a state folder outside the home folder
    - `docs/snapshots.md`, `docs/internals/releases-and-linux.md`
  - New files of the fork: none
- Proof: `scripts/check-sandbox-writes.sh`
- On upstream sync: keep the two rules and the later `deny` beside whatever upstream does in the profile. Drop them when
  upstream's launcher passes the script's outer-folder cases without them.
- Depends on: upstream-08ab114cf
