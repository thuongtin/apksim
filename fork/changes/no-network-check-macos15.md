# The --no-network check tells a local answer from a lookup that got out

- PR: #123, on thuongtin/apksim
- Why: on GitHub's macOS 15 runners `check-no-network.sh` failed with the Mac's own name resolving under
  `--no-network`. `/etc/hosts` there lists that name, which answers it. With the network denied, a name nothing local
  knows was refused and no packet carried it (macOS 15.8.3, Intel). The way through a running instance (`refill`)
  answered nothing on the arm64 runner and left no trace of why. Its error there (run 51920858968): dyld aborted
  `/bin/sh` (arm64e) on the arm64 `libloopback.dylib` the check still had in its environment, which no instance does.
- Behavior to keep:
  - A name from outside (`example.com`) is refused in every way of starting, wherever it resolves without the option.
  - The Mac's own `.local` name is asked too, and skipped only where `/etc/hosts` names it.
  - A way that answers nothing prints the end of its error, with no address and no host name.
  - `refill` starts the launcher from the first JVM, as `Standby.spawnNext` does.
  - On CI, `example.com` not resolving without the option is a failure.
- Touches:
  - Upstream files changed:
    - `docs/internals/network.md`: "What `--no-network` holds"
  - New files of the fork:
    - `scripts/check-no-network.sh`
    - `scripts/no-network-probe.c`
- Proof: `scripts/check-no-network.sh` on a Mac with a network; the "No network" step of the Mac job on `macos-15`.
- On upstream sync: nothing of upstream's runs differently. Keep the outside name: it is what still shows a leak where
  the own name is in `/etc/hosts`.
- Depends on: `no-network-loopback-only.md`
