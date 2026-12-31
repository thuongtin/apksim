# --stop-standbys ends standbys only

- PR: #91, on thuongtin/apksim
- Why: a standby that was killed leaves its `.pid` file, and the system gives its number to another process in time.
  `apksim --stop-standbys` (which `apksim use` and `install.sh` run too) sent a signal to whatever process had the number.
- Behavior to keep:
  - A process a `.pid` file names gets a signal only when its command line is a standby's for that socket: `apksim --standby
    SOCK`, or the JVM's `-Dapksim.standby=SOCK` (`-Dapksim.art.standby=SOCK` for the ART engine's), a space in the path or not. One that only names the socket's log does not.
  - When `ps` does not say what a process that is there runs, it gets no signal, its socket and `.pid` stay, and a line on
    stderr says so. The exit status is still 0.
  - Standbys of the folder, those of a pool and of a crawl's workers, are stopped, and their sockets and `.pid` files go, as
    do those of one that is gone.
- Touches:
  - Upstream files changed:
    - `apksim`: `stop_standby`, in the `--stop-standbys` branch
    - `scripts/run-quick-checks.py`: the check
    - `docs/internals/launch.md`, `docs/internals/scripts-docs-ci.md`
  - New files of the fork:
    - `scripts/check-stop-standbys.sh`
- Proof: `scripts/check-stop-standbys.sh`
- On upstream sync: keep a new flag set upstream adds to the lists of names; drop this change when upstream passes the
  proof without it.
- Depends on: none.
